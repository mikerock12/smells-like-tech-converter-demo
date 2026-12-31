@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package br.com.smellsliketech.converter.ui

import br.com.smellsliketech.converter.traduzNumerada
import br.com.smellsliketech.converter.traduz
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.Switch
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.PaddingValues
import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.smellsliketech.converter.musica.ClipeMusical
import br.com.smellsliketech.converter.musica.DspDaMusica
import br.com.smellsliketech.converter.musica.EfeitoMusical
import br.com.smellsliketech.converter.musica.Envio
import br.com.smellsliketech.converter.musica.FaixaMusical
import br.com.smellsliketech.converter.musica.MasterDaMusica
import br.com.smellsliketech.converter.musica.Musica
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.launch
import br.com.smellsliketech.converter.musica.COLUNA_DAS_ONDAS
import androidx.compose.foundation.ExperimentalFoundationApi
import br.com.smellsliketech.converter.musica.MusicaViewModel
import br.com.smellsliketech.converter.musica.NucleoNativo
import br.com.smellsliketech.converter.musica.ProjetoMusical
import br.com.smellsliketech.converter.musica.SeparacaoDaMusica
import java.util.UUID
import org.json.JSONObject
import kotlin.math.log10
import kotlin.math.roundToLong

private fun nivel(pico: Float) = ((20 * log10(pico + 1e-9f) + 60) / 60).coerceIn(0f, 1f)

private fun cor(hex: String?): Color = runCatching { Color(android.graphics.Color.parseColor(hex ?: "#FF7A18")) }.getOrDefault(Color(0xFFFF7A18))

private fun novoId(prefixo: String) = "$prefixo-${UUID.randomUUID().toString().replace("-", "").take(14)}"

/**
 * Criação musical no Android: gravar faixas ouvindo as outras, mixer, efeitos, separação por IA
 * e exportação. A licença vale como no resto do app (teste de 7 dias, depois a compra); nada
 * de limite de projetos ou faixas.
 */
@Composable
fun TelaDaMusica(modelo: MusicaViewModel, podeCriar: Boolean, abrirLicenca: () -> Unit, voltar: () -> Unit,
    envioDoPlayer: br.com.smellsliketech.converter.player.EnvioDoPlayer? = null, aoImportarDoPlayer: () -> Unit = {},
    abrirNoPlayer: ((android.net.Uri, String) -> Unit)? = null) {
    val projeto = modelo.projeto
    LaunchedEffect(projeto == null) { if (projeto == null) modelo.recarregar() }
    if (projeto == null) {
        BackHandler(onBack = voltar)
        ListaDeProjetosMusicais(modelo, podeCriar, abrirLicenca, voltar)
        return
    }
    BackHandler { if (modelo.gravando != null) modelo.pararGravacao() else modelo.fechar() }
    var aba by rememberSaveable { mutableIntStateOf(0) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { modelo.fechar() }, enabled = modelo.gravando == null) { Text(traduz("← Projetos")) }
                OutlinedTextField(projeto.titulo, { t -> modelo.mudar("titulo") { it.copy(titulo = t.take(80)) } }, Modifier.weight(1f), singleLine = true, label = { Text(traduz("Projeto")) })
                TextButton(onClick = modelo::desfazer, enabled = modelo.podeDesfazer) { Text("↶") }
                TextButton(onClick = modelo::refazer, enabled = modelo.podeRefazer) { Text("↷") }
            }
            Transporte(modelo, projeto, podeCriar, abrirLicenca)
            ImportarDoPlayer(envioDoPlayer, habilitado = modelo.andamento == null && modelo.gravando == null) { uri ->
                val lease = br.com.smellsliketech.converter.player.CoordenadorDeHandoff.consumir("music-studio")
                aoImportarDoPlayer()
                modelo.importar(uri, lease?.intervalo ?: envioDoPlayer?.intervalo)
            }
            modelo.mensagem?.let { Text(traduzNumerada(it), Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(10.dp).pointerInput(Unit) { detectTapGestures { modelo.mensagem = null } }, fontSize = 13.sp) }
            if (modelo.soltas.isNotEmpty()) Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(traduz("{0} tomada(s) ficaram gravadas sem entrar no projeto.", (modelo.soltas.size).toString()), Modifier.weight(1f), fontSize = 13.sp)
                OutlinedButton(onClick = modelo::recuperarSoltas) { Text(traduz("Recuperar")) }
            }
            modelo.andamento?.let { (etapa, fracao) ->
                Column(Modifier.padding(horizontal = 12.dp)) {
                    // Porcentagem e tempo também na notificação: continua com a tela apagada ou em outro app.
                    Text("${traduz(etapa)} · ${br.com.smellsliketech.converter.conversao.textoDoAndamento((fracao * 100).toInt(), modelo.restante)}", fontSize = 12.sp)
                    LinearProgressIndicator(progress = { fracao.toFloat() }, modifier = Modifier.fillMaxWidth())
                    TextButton(onClick = modelo::cancelar) { Text(traduz("Cancelar")) }
                    AvisoDeBateria()
                }
            }
            val abas = listOf("Faixas", "Gravar", "Mixer", "Tempo e tom", "FX", "Separar", "Dublar", "Exportar")
            ScrollableTabRow(selectedTabIndex = aba, edgePadding = 8.dp) {
                abas.forEachIndexed { i, rotulo -> Tab(selected = aba == i, onClick = { aba = i }, text = { Text(traduz(rotulo)) }) }
            }
            Box(Modifier.weight(1f)) {
                when (aba) {
                    0 -> AbaDasFaixas(modelo, projeto) { id -> modelo.alvoDeEfeitos = id; aba = 4 }
                    1 -> AbaDeGravar(modelo, projeto)
                    2 -> AbaDoMixer(modelo, projeto)
                    3 -> AbaDeTempoETom(modelo, projeto)
                    4 -> AbaDeEfeitos(modelo, projeto)
                    5 -> AbaDeSeparar(modelo, projeto)
                    6 -> AbaDeDublar(modelo, projeto)
                    else -> AbaDeExportar(modelo, projeto, podeCriar, abrirLicenca, abrirNoPlayer)
                }
            }
        }
    }
    if (modelo.perguntarSaida) AlertDialog(
        onDismissRequest = modelo::cancelarSaida,
        title = { Text(traduz("Salvar o projeto?")) },
        text = { Text(traduz("Suas últimas alterações ainda não foram salvas neste celular.")) },
        confirmButton = { TextButton(onClick = modelo::salvarESair) { Text(traduz("Salvar e sair")) } },
        dismissButton = {
            Row {
                TextButton(onClick = modelo::sairSemSalvar) { Text(traduz("Sair sem salvar")) }
                TextButton(onClick = modelo::cancelarSaida) { Text(traduz("Continuar editando")) }
            }
        },
    )
}

@Composable
private fun ListaDeProjetosMusicais(modelo: MusicaViewModel, podeCriar: Boolean, abrirLicenca: () -> Unit, voltar: () -> Unit) {
    var pesquisa by rememberSaveable { mutableStateOf("") }
    var excluindo by remember { mutableStateOf<br.com.smellsliketech.converter.musica.ResumoDoProjeto?>(null) }
    val contextoDaLista = androidx.compose.ui.platform.LocalContext.current
    excluindo?.let { r ->
        DialogoDeExcluirNoEstudio(
            projectId = r.id,
            titulo = r.titulo,
            apagarLocal = { modelo.biblioteca.apagar(r.id) },
            aoConcluir = { msg -> excluindo = null; modelo.recarregar(); android.widget.Toast.makeText(contextoDaLista, traduzNumerada(msg), android.widget.Toast.LENGTH_LONG).show() },
            cancelar = { excluindo = null },
        )
    }
    val abrirArquivo = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(modelo::abrirArquivo) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        LazyColumn(Modifier.fillMaxSize().safeDrawingPadding(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { TextButton(onClick = voltar) { Text(traduz("← Início")) } }
            item {
                Text(traduz("CRIAÇÃO MUSICAL"), color = MaterialTheme.colorScheme.secondary, fontWeight = FontWeight.Bold, fontSize = 12.sp, letterSpacing = 2.sp)
                Text(traduz("Grave, mixe e separe faixas"), fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(traduz("Grave uma faixa ouvindo as outras, importe áudios, separe voz, bateria e baixo por IA, aplique efeitos e exporte. Tudo fica no celular. Use fone com fio ou interface USB: com Bluetooth o atraso varia."), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!podeCriar) OutlinedButton(onClick = abrirLicenca) { Text(traduz("O teste acabou: ativar a licença")) }
            }
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(traduz("Salvar automaticamente"), fontWeight = FontWeight.Bold)
                        Text(traduz("Desligado: pergunta o que fazer ao sair do projeto."), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(modelo.salvarAutomaticamente, modelo::definirSalvamentoAutomatico, Modifier.semantics { contentDescription = traduz("Salvar projetos automaticamente") })
                }
            }
            item { Text(traduz("COMEÇAR UM PROJETO"), color = MaterialTheme.colorScheme.secondary, fontSize = 11.sp, letterSpacing = 2.sp) }
            items(Musica.MODELOS) { m ->
                Card(onClick = { if (podeCriar) modelo.criar(m.id) else abrirLicenca() }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = traduz("Modelo {0}", traduz(m.rotulo)) }) {
                    Column(Modifier.padding(14.dp)) {
                        Text(traduz(m.rotulo), fontWeight = FontWeight.Bold)
                        Text(m.faixas.joinToString(", ") { traduz(it) } + if (m.barramentos.isNotEmpty()) traduz(" · barramentos: {0}", m.barramentos.joinToString(", ") { traduz(it) }) else "", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item { OutlinedButton(onClick = { abrirArquivo.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }) { Text(traduz("Abrir um .sltmusic")) } }
            if (modelo.carregandoLista) item { Text(traduz("Carregando os projetos salvos…"), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (modelo.lista.isNotEmpty()) {
                item { Text(traduz("PROJETOS NESTE CELULAR"), color = MaterialTheme.colorScheme.secondary, fontSize = 11.sp, letterSpacing = 2.sp) }
                item { PesquisaDeProjetos(pesquisa, { pesquisa = it }) }
                val achados = modelo.lista.filter { combinaComAPesquisa(it.titulo, pesquisa) }
                if (achados.isEmpty()) item { Text(traduz("Nenhum projeto com esse nome."), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                items(achados, key = { it.id }) { r ->
                    var menu by remember { mutableStateOf(false) }
                    Card(onClick = { modelo.abrirSalvo(r.id) }, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(traduz(r.titulo), fontWeight = FontWeight.Bold)
                                Text("${r.faixas} ${traduz(if (r.faixas == 1) "faixa" else "faixas")} · ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(r.atualizado))}", fontSize = 12.sp)
                            }
                            Box {
                                TextButton(onClick = { menu = true }) { Text("⋯") }
                                DropdownMenu(menu, { menu = false }) {
                                    DropdownMenuItem(text = { Text(traduz("Excluir…")) }, onClick = { menu = false; excluindo = r })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Transporte(modelo: MusicaViewModel, projeto: ProjetoMusical, podeCriar: Boolean, abrirLicenca: () -> Unit) {
    val posicao = Musica.posicao(projeto, modelo.posicao)
    val duracao = Musica.duracaoEmQuadros(projeto)
    val livre = modelo.gravando == null
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant)) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val compacto = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp)
        OutlinedButton(onClick = { modelo.saltar("inicio") }, enabled = livre, contentPadding = compacto, modifier = Modifier.semantics { contentDescription = traduz("Voltar ao início") }) { Text("⏮") }
        OutlinedButton(onClick = { modelo.saltar("voltar") }, enabled = livre, contentPadding = compacto, modifier = Modifier.semantics { contentDescription = traduz("Recuar 15 segundos") }) { Text("−15") }
        Button(onClick = modelo::tocarOuParar, modifier = Modifier.semantics { contentDescription = if (modelo.tocando) traduz("Parar") else traduz("Tocar") }) { Text(if (modelo.tocando) "⏹" else "▶") }
        OutlinedButton(onClick = { modelo.saltar("avancar") }, enabled = livre, contentPadding = compacto, modifier = Modifier.semantics { contentDescription = traduz("Avançar 15 segundos") }) { Text("+15") }
        OutlinedButton(onClick = { modelo.saltar("final") }, enabled = livre && duracao > 0, contentPadding = compacto, modifier = Modifier.semantics { contentDescription = traduz("Ir para os 15 segundos finais") }) { Text("⏭") }
        Button(
            onClick = { if (modelo.gravando != null) modelo.pararGravacao() else if (podeCriar) modelo.gravar() else abrirLicenca() },
            modifier = Modifier.semantics { contentDescription = if (modelo.gravando != null) traduz("Parar a gravação") else traduz("Gravar agora (REC)") },
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Color(0xFFE53935)),
        ) { Text(if (modelo.gravando != null) "■ ${"%.1f".format(modelo.segundosGravados)} s" else "● REC") }
        Column {
            Text(traduz(posicao.texto), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(Musica.tempo(projeto, modelo.posicao), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        }
        FilterChip(projeto.loop.ligado, { modelo.mudar { p -> p.copy(loop = if (p.loop.fim > p.loop.inicio) p.loop.copy(ligado = !p.loop.ligado) else p.loop.copy(ligado = true, inicio = 0, fim = maxOf(Musica.arredondar(Musica.quadrosPorCompasso(p) * 4), Musica.duracaoEmQuadros(p)))) } }, { Text(traduz("⟲ Loop")) })
        FilterChip(projeto.metronomo.ligado, { modelo.mudar { p -> p.copy(metronomo = p.metronomo.copy(ligado = !p.metronomo.ligado)) } }, { Text(traduz("♩ Metrônomo")) })
        OutlinedButton(onClick = { modelo.mudar("bpm") { p -> p.copy(bpm = (p.bpm - 1).coerceAtLeast(Musica.BPM_MINIMO)) } }) { Text("−") }
        Text(traduz("{0} BPM", (projeto.bpm.roundToLong()).toString()))
        OutlinedButton(onClick = { modelo.mudar("bpm") { p -> p.copy(bpm = (p.bpm + 1).coerceAtMost(Musica.BPM_MAXIMO)) } }) { Text("+") }
    }
    // Barra de posição: move todas as faixas juntas, tocando ou não.
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(Musica.tempo(projeto, minOf(modelo.posicao, duracao)), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        Slider(
            value = if (duracao > 0) (modelo.posicao.toFloat() / duracao).coerceIn(0f, 1f) else 0f,
            onValueChange = { modelo.saltar("barra", it.toDouble()) },
            enabled = livre && duracao > 0,
            modifier = Modifier.weight(1f).semantics { contentDescription = traduz("Posição de todas as faixas") },
        )
        Text(Musica.tempo(projeto, duracao), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
    }
    }
}

private data class TrechoDaFaixa(val clipe: String, val inicio: Long, val fim: Long)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AbaDasFaixas(modelo: MusicaViewModel, projeto: ProjetoMusical, efeitos: (String) -> Unit) {
    var zoom by rememberSaveable { mutableStateOf(40f) }
    var selecionado by rememberSaveable { mutableStateOf<String?>(null) }
    var trecho by remember(projeto.id) { mutableStateOf<TrechoDaFaixa?>(null) }
    var moverClipe by rememberSaveable { mutableStateOf(false) }
    val importar = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> uris.forEach(modelo::importar) }
    val rolagem = rememberScrollState()
    var acompanhar by rememberSaveable { mutableStateOf(true) }
    // Tocando, a linha do tempo acompanha o cursor quando ele sai da parte visível.
    LaunchedEffect(acompanhar, zoom, projeto.taxa) {
        if (!acompanhar) return@LaunchedEffect
        snapshotFlow { modelo.posicao to modelo.tocando }.collect { (posicao, tocando) ->
            val visivel = rolagem.viewportSize
            if (!tocando || visivel <= 0) return@collect
            val x = (posicao.toFloat() / projeto.taxa * zoom).toInt()
            if (x < rolagem.value || x > rolagem.value + visivel * 0.9f)
                rolagem.scrollTo((x - visivel / 10).coerceIn(0, rolagem.maxValue))
        }
    }
    val densidade = LocalDensity.current
    val total = maxOf(Musica.duracaoEmQuadros(projeto) + projeto.taxa * 30L, projeto.taxa * 60L)
    val larguraDp = with(densidade) { (total.toFloat() / projeto.taxa * zoom).toDp() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { modelo.mudar { p -> p.copy(faixas = p.faixas + Musica.novaFaixa(novoId("faixa"), "Faixa ${p.faixas.size + 1}", p.faixas.size)) } }) { Text(traduz("+ Faixa")) }
                OutlinedButton(onClick = { importar.launch(arrayOf("audio/*")) }) { Text(traduz("Importar áudio")) }
                OutlinedButton(onClick = modelo::salvarArquivo) { Text(traduz("Salvar")) }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (modelo.salvarAutomaticamente) traduz("Salvar automaticamente") else if (modelo.alteracoesPendentes) traduz("Alterações não salvas") else traduz("Perguntar ao sair"), Modifier.weight(1f), fontSize = 12.sp)
                Switch(modelo.salvarAutomaticamente, modelo::definirSalvamentoAutomatico, Modifier.semantics { contentDescription = traduz("Salvar este projeto automaticamente") })
            }
            IndicadorDoSltCloud()
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(!moverClipe, { moverClipe = false }, { Text(traduz("Selecionar trecho")) })
                FilterChip(moverClipe, { moverClipe = true; trecho = null }, { Text(traduz("Mover clipe")) })
            }
        }
        // Fica no alto enquanto as faixas rolam: zoom e a barra que leva a qualquer ponto da música.
        stickyHeader(key = "rolagem-da-linha-do-tempo") {
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(traduz("Zoom"), fontSize = 12.sp)
                    Slider(zoom, { zoom = it }, Modifier.weight(1f), valueRange = 8f..300f)
                }
                BarraDaLinhaDoTempo(rolagem, modelo.posicao.toFloat() / projeto.taxa * zoom)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(traduz("Acompanhar a reprodução"), Modifier.weight(1f), fontSize = 12.sp)
                    Switch(acompanhar, { acompanhar = it }, Modifier.semantics { contentDescription = traduz("Acompanhar a reprodução") })
                }
            }
        }
        items(projeto.faixas.filter { it.oculta != true }, key = { it.id }) { faixa ->
            CartaoDaFaixa(modelo, projeto, faixa, zoom, larguraDp, rolagem, selecionado, efeitos, moverClipe, trecho, { trecho = it }) {
                selecionado = it
                trecho = null
            }
            val intervalo = trecho
            val clipe = faixa.clipes.find { it.id == intervalo?.clipe }
            if (intervalo != null && clipe != null && intervalo.fim > intervalo.inicio &&
                intervalo.inicio >= clipe.inicio && intervalo.fim <= clipe.fim) {
                EditorDoTrecho(modelo, projeto, faixa, clipe, intervalo) { trecho = null }
            }
        }
        projeto.faixas.filter { it.oculta == true }.takeIf { it.isNotEmpty() }?.let { ocultas ->
            item { FlowRow { ocultas.forEach { f -> TextButton(onClick = { modelo.mudarFaixa(f.id) { it.copy(oculta = false) } }) { Text(traduz("Mostrar {0}", (f.nome).toString())) } } } }
        }
        selecionado?.takeIf { trecho == null }?.let { id ->
            val par = projeto.faixas.firstNotNullOfOrNull { f -> f.clipes.firstOrNull { it.id == id }?.let { f to it } }
            if (par != null) item { EditorDoClipe(modelo, projeto, par.first, par.second) { selecionado = null } }
        }
    }
}

@Composable
private fun CartaoDaFaixa(modelo: MusicaViewModel, projeto: ProjetoMusical, faixa: FaixaMusical, zoom: Float, larguraDp: androidx.compose.ui.unit.Dp, rolagem: androidx.compose.foundation.ScrollState, selecionado: String?, efeitos: (String) -> Unit,
                        mover: Boolean, trecho: TrechoDaFaixa?, marcar: (TrechoDaFaixa?) -> Unit, selecionar: (String?) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var renomear by remember { mutableStateOf(false) }
    if (renomear) {
        var nome by remember { mutableStateOf(faixa.nome) }
        AlertDialog(onDismissRequest = { renomear = false }, title = { Text(traduz("Renomear faixa")) },
            text = { OutlinedTextField(nome, { nome = it.take(60) }, singleLine = true, label = { Text(traduz("Nome da faixa")) }) },
            confirmButton = { TextButton(onClick = { modelo.mudarFaixa(faixa.id) { it.copy(nome = nome.trim()) }; renomear = false }, enabled = nome.isNotBlank()) { Text(traduz("Salvar")) } },
            dismissButton = { TextButton(onClick = { renomear = false }) { Text(traduz("Cancelar")) } })
    }
    val alternativas = faixa.clipes.mapNotNull { clipe ->
        val atual = projeto.midias.firstOrNull { it.id == clipe.midia }
        val restaurada = atual?.restauracao != null
        val destino = if (restaurada) atual?.origem else projeto.midias.firstOrNull { it.origem == atual?.id && it.restauracao != null }?.id
        destino?.let { Triple(clipe, it, restaurada) }
    }
    val corDaFaixa = cor(faixa.cor)
    Card(Modifier.fillMaxWidth().semantics { contentDescription = traduz("Faixa {0}", faixa.nome) }) {
        Column(Modifier.padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(6.dp).height(28.dp).background(corDaFaixa))
                OutlinedTextField(faixa.nome, { t -> modelo.mudarFaixa(faixa.id, "nome-${faixa.id}") { it.copy(nome = t.take(60)) } }, Modifier.weight(1f).padding(start = 6.dp), singleLine = true)
                Box {
                    TextButton(onClick = { menu = true }, modifier = Modifier.semantics { contentDescription = traduz("Mais ações de {0}", faixa.nome) }) { Text("⋯") }
                    DropdownMenu(menu, { menu = false }) {
                        for ((clipe, destino, restaurada) in alternativas) {
                            val sufixo = if (alternativas.size > 1) " · ${clipe.nome ?: "Clipe"}" else ""
                            DropdownMenuItem(text = { Text((if (restaurada) traduz("Alternar para versão bruta") else traduz("Alternar para versão restaurada")) + sufixo) }, onClick = {
                                menu = false
                                modelo.mudarFaixa(faixa.id) { f -> f.copy(clipes = f.clipes.map { if (it.id == clipe.id) it.copy(midia = destino) else it }) }
                            })
                        }
                        DropdownMenuItem(text = { Text(if (faixa.mudo) traduz("Desmutar faixa") else traduz("Mutar faixa")) }, onClick = { menu = false; modelo.mudarFaixa(faixa.id) { it.copy(mudo = !it.mudo) } })
                        DropdownMenuItem(text = { Text(if (faixa.solo) traduz("Desativar solo") else traduz("Ouvir em solo")) }, onClick = { menu = false; modelo.mudarFaixa(faixa.id) { it.copy(solo = !it.solo) } })
                        DropdownMenuItem(text = { Text(traduz("Renomear faixa")) }, onClick = { menu = false; renomear = true })
                        DropdownMenuItem(text = { Text(traduz("Filtros e efeitos")) }, onClick = { menu = false; efeitos(faixa.id) })
                        DropdownMenuItem(text = { Text(traduz("Propriedades do clipe")) }, enabled = faixa.clipes.isNotEmpty(), onClick = {
                            menu = false
                            selecionar(faixa.clipes.firstOrNull { it.id == selecionado }?.id ?: faixa.clipes.firstOrNull()?.id)
                        })
                        DropdownMenuItem(text = { Text(traduz("Duplicar")) }, onClick = { menu = false; modelo.mudar { p -> val i = p.faixas.indexOf(faixa); p.copy(faixas = p.faixas.toMutableList().apply { add(i + 1, faixa.copy(id = novoId("faixa"), nome = "${faixa.nome} (cópia)", gravar = false, solo = false, clipes = faixa.clipes.map { it.copy(id = novoId("clipe")) })) }) } })
                        DropdownMenuItem(text = { Text(traduz("Mover para cima")) }, onClick = { menu = false; modelo.mudar { p -> val i = p.faixas.indexOf(faixa); if (i <= 0) p else p.copy(faixas = p.faixas.toMutableList().apply { add(i - 1, removeAt(i)) }) } })
                        DropdownMenuItem(text = { Text(traduz("Mover para baixo")) }, onClick = { menu = false; modelo.mudar { p -> val i = p.faixas.indexOf(faixa); if (i >= p.faixas.size - 1) p else p.copy(faixas = p.faixas.toMutableList().apply { add(i + 1, removeAt(i)) }) } })
                        DropdownMenuItem(text = { Text(traduz("Criar barramento para ela")) }, onClick = { menu = false; modelo.mudar { p -> val bus = br.com.smellsliketech.converter.musica.Barramento(novoId("bus"), "Bus ${faixa.nome}"); p.copy(barramentos = p.barramentos + bus, faixas = p.faixas.map { if (it.id == faixa.id) it.copy(saida = bus.id) else it }) } })
                        DropdownMenuItem(text = { Text(traduz("Ocultar")) }, onClick = { menu = false; modelo.mudarFaixa(faixa.id) { it.copy(oculta = true) } })
                        DropdownMenuItem(text = { Text(traduz("Remover (Desfazer volta)")) }, onClick = { menu = false; modelo.mudar { p -> p.copy(faixas = p.faixas.filter { it.id != faixa.id }) } })
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(faixa.gravar, { modelo.mudar { p -> p.copy(faixas = p.faixas.map { it.copy(gravar = if (it.id == faixa.id) !it.gravar else false) }) } }, { Text(traduz("REC")) }, Modifier.semantics { contentDescription = traduz("Armar {0}", faixa.nome) })
                FilterChip(faixa.monitorar, { modelo.mudarFaixa(faixa.id) { it.copy(monitorar = !it.monitorar) } }, { Text(traduz("MON")) })
                FilterChip(faixa.solo, { modelo.mudarFaixa(faixa.id) { it.copy(solo = !it.solo) } }, { Text("S") })
                FilterChip(faixa.mudo, { modelo.mudarFaixa(faixa.id) { it.copy(mudo = !it.mudo) } }, { Text("M") })
                val m = modelo.medidores[faixa.id]
                LinearProgressIndicator(progress = { if (m == null) 0f else nivel(maxOf(m[0], m[1])) }, modifier = Modifier.weight(1f))
            }
            AjusteDaMusica("Volume de ${faixa.nome}", Musica.volumeParaPercentual(faixa.ganhoDb).toDouble(), 0.0, 100.0, 1.0, rotulo = "Vol", valorTexto = "${Musica.volumeParaPercentual(faixa.ganhoDb)}") { v -> modelo.mudarFaixa(faixa.id, "vol-${faixa.id}") { it.copy(ganhoDb = Musica.percentualParaVolume(v)) } }
            AjusteDaMusica("Pan de ${faixa.nome}", faixa.pan, -100.0, 100.0, Musica.PASSO_PAN, rotulo = "Pan", valorTexto = Musica.textoDoPan(faixa.pan)) { v -> modelo.mudarFaixa(faixa.id, "pan-${faixa.id}") { it.copy(pan = v) } }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Box(Modifier.fillMaxWidth().height(64.dp).horizontalScroll(rolagem)) {
                    Pista(modelo, projeto, faixa, zoom, larguraDp, corDaFaixa, selecionado, mover, trecho, marcar, selecionar)
                }
            }
        }
    }
}

@Composable
private fun Pista(modelo: MusicaViewModel, projeto: ProjetoMusical, faixa: FaixaMusical, zoom: Float, larguraDp: androidx.compose.ui.unit.Dp, corDaFaixa: Color, selecionado: String?,
                  mover: Boolean, trecho: TrechoDaFaixa?, marcar: (TrechoDaFaixa?) -> Unit, selecionar: (String?) -> Unit) {
    val taxa = projeto.taxa
    val picos = modelo.picos
    val onda = modelo.ondasDasFaixas[faixa.id]
    Canvas(
        Modifier.width(larguraDp).height(64.dp).background(Color(0x14FFFFFF), RoundedCornerShape(6.dp))
            .pointerInput(faixa.clipes, zoom) {
                detectTapGestures { ponto ->
                    val quadro = (ponto.x / zoom * taxa).roundToLong()
                    val clipe = faixa.clipes.lastOrNull { quadro in it.inicio until it.fim }
                    if (clipe != null) selecionar(clipe.id) else modelo.irPara(quadro)
                }
            }
            .pointerInput(faixa.clipes, zoom, mover) {
                var arrasto = 0f
                var ancora = 0L
                var alvo: ClipeMusical? = null
                detectHorizontalDragGestures(onDragStart = { pos ->
                    arrasto = 0f
                    ancora = (pos.x / zoom * taxa).roundToLong()
                    alvo = faixa.clipes.lastOrNull { ancora in it.inicio until it.fim }
                    alvo?.let { selecionar(it.id) }
                }, onDragCancel = { marcar(null) }, onDragEnd = {
                    val c = alvo ?: return@detectHorizontalDragGestures
                    if (mover) {
                        val delta = (arrasto / zoom * taxa).roundToLong()
                        modelo.mudarFaixa(faixa.id) { f -> f.copy(clipes = f.clipes.map { if (it.id == c.id) it.copy(inicio = maxOf(0L, it.inicio + delta)) else it }) }
                    }
                }) { _, d ->
                    arrasto += d
                    val c = alvo ?: return@detectHorizontalDragGestures
                    if (!mover) {
                        val fim = (ancora + (arrasto / zoom * taxa).roundToLong()).coerceIn(c.inicio, c.fim)
                        marcar(TrechoDaFaixa(c.id, minOf(ancora, fim), maxOf(ancora, fim)).takeIf { fim != ancora })
                    }
                }
            },
    ) {
        for (clipe in faixa.clipes) {
            val x = clipe.inicio.toFloat() / taxa * zoom
            val w = maxOf(2f, clipe.duracao.toFloat() / taxa * zoom)
            drawRect(corDaFaixa.copy(alpha = if (clipe.mudo) 0.12f else 0.25f), Offset(x, 0f), Size(w, size.height))
            val p = picos[clipe.midia]
            val corDaOnda = corDaFaixa.copy(alpha = if (clipe.mudo || faixa.mudo) 0.4f else 1f)
            if (onda != null && !clipe.mudo) {
                // A onda como soa: volume, pan, ganho do clipe e efeitos. Acima de 0 dBFS fica vermelha.
                val colunas = onda.size / 2
                var px = 0f
                while (px < w) {
                    val k = (((x + px) / zoom * taxa) / COLUNA_DAS_ONDAS).toInt()
                    if (k >= colunas) break
                    val baixo = onda[k * 2]; val alto = onda[k * 2 + 1]
                    val y0 = (1 - alto.coerceIn(-1f, 1f)) / 2 * size.height
                    val y1 = (1 - baixo.coerceIn(-1f, 1f)) / 2 * size.height
                    val cor = if (alto > 1f || baixo < -1f) Color(0xFFFF4D4D) else corDaOnda
                    drawLine(cor, Offset(x + px, y0), Offset(x + px, maxOf(y1, y0 + 1f)), 1.5f)
                    px += 2f
                }
            } else if (p != null) {
                // Enquanto a onda processada não fica pronta: a mídia com o volume da faixa e do clipe.
                val ganho = Musica.dbParaLinear(faixa.ganhoDb + clipe.ganhoDb).toFloat()
                val colunas = p.size / 2
                var px = 0f
                while (px < w) {
                    val k = ((clipe.inicioNaMidia + px / w * clipe.duracao * (clipe.velocidade ?: 1.0)) / 1024).toInt().coerceIn(0, colunas - 1)
                    val y0 = (1 - (p[k * 2 + 1] * ganho).coerceIn(-1f, 1f)) / 2 * size.height
                    val y1 = (1 - (p[k * 2] * ganho).coerceIn(-1f, 1f)) / 2 * size.height
                    drawLine(corDaOnda, Offset(x + px, y0), Offset(x + px, maxOf(y1, y0 + 1f)), 1.5f)
                    px += 2f
                }
            }
            if (clipe.id == selecionado) drawRect(Color.White, Offset(x, 0f), Size(w, size.height), style = androidx.compose.ui.graphics.drawscope.Stroke(3f))
            if (clipe.id == trecho?.clipe) drawRect(Color(0x58FFBE50),
                Offset(trecho.inicio.toFloat() / taxa * zoom, 0f), Size((trecho.fim - trecho.inicio).toFloat() / taxa * zoom, size.height))
        }
        val cursor = modelo.posicao.toFloat() / taxa * zoom
        drawLine(Color(0xFFFF7A18), Offset(cursor, 0f), Offset(cursor, size.height), 3f)
    }
}

@Composable
private fun EditorDoTrecho(modelo: MusicaViewModel, projeto: ProjetoMusical, faixa: FaixaMusical, clipe: ClipeMusical,
                          trecho: TrechoDaFaixa, fechar: () -> Unit) {
    var ganho by remember { mutableStateOf(-3.0) }
    var efeito by remember { mutableStateOf("passa-alta") }
    fun editar(manter: Boolean = false, excluir: Boolean = false, delta: Double = 0.0) {
        val partes = buildList {
            if (!manter && trecho.inicio > clipe.inicio) add(clipe.recortar(clipe.inicio, trecho.inicio, novoId("clipe")))
            if (!excluir) add(clipe.recortar(trecho.inicio, trecho.fim).copy(ganhoDb = (clipe.ganhoDb + delta).coerceIn(-60.0, 24.0)))
            if (!manter && trecho.fim < clipe.fim) add(clipe.recortar(trecho.fim, clipe.fim, novoId("clipe")))
        }
        modelo.mudarFaixa(faixa.id) { f -> f.copy(clipes = f.clipes.flatMap { if (it.id == clipe.id) partes else listOf(it) }) }
        fechar()
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(8.dp)) {
            Text(traduz("Trecho {0}–{1} s", ("%.3f".format(trecho.inicio.toDouble() / projeto.taxa)).toString(), ("%.3f".format(trecho.fim.toDouble() / projeto.taxa)).toString()), fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { editar() }) { Text(traduz("Dividir nas bordas")) }
                OutlinedButton(onClick = { editar(manter = true) }) { Text(traduz("Manter só o trecho")) }
                OutlinedButton(onClick = { editar(excluir = true) }) { Text(traduz("Excluir trecho")) }
            }
            AjusteDaMusica("Trecho (dB)", ganho, -60.0, 24.0, 0.5) { ganho = it }
            OutlinedButton(onClick = { editar(delta = ganho) }) { Text(traduz("Aplicar ganho")) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("passa-alta" to "Passa-alta", "passa-baixa" to "Passa-baixa", "compressor" to "Compressor").forEach { (id, nome) ->
                    FilterChip(efeito == id, { efeito = id }, { Text(traduz(nome)) })
                }
            }
            OutlinedButton(onClick = { modelo.efeitoNoTrecho(faixa, clipe, trecho.inicio, trecho.fim, efeito); fechar() },
                enabled = modelo.andamento == null) { Text(traduz("Aplicar efeito")) }
        }
    }
}

@Composable
private fun EditorDoClipe(modelo: MusicaViewModel, projeto: ProjetoMusical, faixa: FaixaMusical, clipe: ClipeMusical, fechar: () -> Unit) {
    fun mudarClipe(juntar: String? = null, f: (ClipeMusical) -> ClipeMusical) = modelo.mudarFaixa(faixa.id, juntar) { t -> t.copy(clipes = t.clipes.map { if (it.id == clipe.id) f(it) else it }) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(traduz("{0} em {1} s", (clipe.nome ?: "Clipe").toString(), ("%.3f".format(clipe.inicio.toDouble() / projeto.taxa)).toString()), fontWeight = FontWeight.Bold)
            // Ajuste fino da posição: para encaixar de ouvido uma tomada já gravada.
            Text(traduz("Posição fina (adiantar ou atrasar o clipe):"), fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(-10, -1, 1, 10).forEach { ms ->
                    OutlinedButton(onClick = {
                        val d = Musica.arredondar(ms * projeto.taxa / 1000.0)
                        mudarClipe("posicao-fina") { c ->
                            val novo = c.inicio + d
                            if (novo >= 0) c.copy(inicio = novo)
                            else { val corte = minOf(-novo, c.duracao - 1); c.copy(inicio = 0, inicioNaMidia = c.inicioNaMidia + Musica.arredondar(corte * (c.velocidade ?: 1.0)), duracao = c.duracao - corte) }
                        }
                    }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text(if (ms > 0) traduz("+{0} ms", ms) else traduz("{0} ms", ms)) }
                }
            }
            Text(traduz("Ganho: {0} dB", ("%.1f".format(clipe.ganhoDb)).toString()), fontSize = 12.sp)
            AjusteDaMusica("Ganho do clipe", clipe.ganhoDb, -24.0, 12.0, Musica.PASSO_GANHO_DB) { v -> mudarClipe("ganho") { it.copy(ganhoDb = v) } }
            Text(traduz("Entrada suave: {0} ms · saída suave: {1} ms", (clipe.entradaSuave * 1000 / projeto.taxa).toString(), (clipe.saidaSuave * 1000 / projeto.taxa).toString()), fontSize = 12.sp)
            val passoSuave = projeto.taxa * Musica.PASSO_SUAVE_SEGUNDOS
            val maximoSuave = minOf(clipe.duracao.toDouble(), projeto.taxa * 5.0)
            AjusteDaMusica("Entrada suave", clipe.entradaSuave.toDouble(), 0.0, maximoSuave, passoSuave) { v -> mudarClipe("fadein") { it.copy(entradaSuave = minOf(v.roundToLong(), it.duracao - it.saidaSuave)) } }
            AjusteDaMusica("Saída suave", clipe.saidaSuave.toDouble(), 0.0, maximoSuave, passoSuave) { v -> mudarClipe("fadeout") { it.copy(saidaSuave = minOf(v.roundToLong(), it.duracao - it.entradaSuave)) } }
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(!clipe.mudo, { a -> mudarClipe { it.copy(mudo = !a) } }); Text(traduz("Tomada ativa")) }
            OutlinedButton(onClick = { modelo.reduzirRuido(faixa.id, clipe.id) }, enabled = modelo.andamento == null) { Text(traduz("Reduzir ruído deste clipe")) }
            Text(traduz("Para gravações com chiado, ventilador ou ar-condicionado ao fundo: aprende o ruído nos trechos mais silenciosos e o tira do clipe todo. Numa música já mixada quase nunca ajuda. A original fica guardada (Desfazer volta)."), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (NucleoNativo.temRestaurador) {
                var perfilDoRestaurador by rememberSaveable { mutableStateOf("auto") }
                Text(traduz("Restaurar áudio (experimental)"), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    br.com.smellsliketech.converter.musica.RestauradorDeAudio.PERFIS.filter { it.id != "manual" }.forEach { p ->
                        FilterChip(perfilDoRestaurador == p.id, { perfilDoRestaurador = p.id }, { Text(traduz(p.rotulo)) })
                    }
                    if (br.com.smellsliketech.converter.musica.Apollo.disponivel)
                        FilterChip(perfilDoRestaurador == "lossy+ia", { perfilDoRestaurador = "lossy+ia" }, { Text(traduz("MP3/AAC + IA (Apollo)")) })
                }
                if (perfilDoRestaurador == "lossy+ia") Text(traduz("O Apollo recria os agudos que a compressão cortou. Baixa o modelo (74 MB) na primeira vez e é lento no celular."), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = { modelo.restaurarAudio(faixa.id, clipe.id, perfilDoRestaurador) }, enabled = modelo.andamento == null) { Text(traduz("Restaurar áudio deste clipe")) }
                Text(traduz("Analisa e trata só o que encontrar (zumbido, estalos, recorte, chiado), neste celular. A versão restaurada entra com o mesmo volume; o menu da faixa alterna original/restaurada. Não recria o que a gravação perdeu."), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val corte = modelo.posicao
                    if (corte > clipe.inicio && corte < clipe.fim) modelo.mudarFaixa(faixa.id) { t ->
                        val esq = corte - clipe.inicio
                        t.copy(clipes = t.clipes.flatMap { if (it.id != clipe.id) listOf(it) else listOf(it.copy(duracao = esq, saidaSuave = 0, entradaSuave = minOf(it.entradaSuave, esq)), it.copy(id = novoId("clipe"), inicio = corte, inicioNaMidia = it.inicioNaMidia + Musica.arredondar(esq * (it.velocidade ?: 1.0)), duracao = it.duracao - esq, entradaSuave = 0, saidaSuave = minOf(it.saidaSuave, it.duracao - esq))) })
                    }
                }) { Text(traduz("Dividir no cursor")) }
                OutlinedButton(onClick = { modelo.mudarFaixa(faixa.id) { t -> t.copy(clipes = t.clipes.filter { it.id != clipe.id }) }; fechar() }) { Text(traduz("Remover clipe")) }
            }
            Text(traduz("A mídia original nunca muda: cortar, mover e remover mexem só no clipe."), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun AbaDeGravar(modelo: MusicaViewModel, projeto: ProjetoMusical) {
    val contexto = LocalContext.current
    var canais by rememberSaveable { mutableIntStateOf(1) }
    val permissao = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) modelo.abrirEntrada(canais) else modelo.mensagem = "Sem a permissão do microfone não dá para gravar. Ela pode ser dada em Configurações → Apps."
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(traduz("Entrada"), fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(canais == 1, { canais = 1 }, { Text(traduz("Mono")) })
            FilterChip(canais == 2, { canais = 2 }, { Text(traduz("Estéreo (interface USB)")) })
        }
        Button(onClick = {
            if (contexto.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) modelo.abrirEntrada(canais) else permissao.launch(Manifest.permission.RECORD_AUDIO)
        }, modifier = Modifier.semantics { contentDescription = traduz("Usar o microfone") }) { Text(if (modelo.entrada == null) traduz("Usar o microfone") else traduz("Trocar a entrada")) }
        modelo.entrada?.let { e ->
            Text("${e.nome} · ${if (e.canais == 1) "mono" else traduz("{0} canais", e.canais)} · ${traduz(if (e.semProcessamento) "sem processamento de voz" else "com o processamento padrão do Android")}", fontSize = 13.sp)
            e.avisos.forEach { Text("⚠ ${traduz(it)}", fontSize = 12.sp) }
            OutlinedButton(onClick = modelo::fecharEntrada) { Text(traduz("Fechar o microfone")) }
        }
        Text(traduz("Use fone com fio ou interface de áudio USB. Com Bluetooth o atraso varia. Sem fone, deixe o MON desligado para não dar microfonia. A gravação é sempre seca e continua com a tela apagada (notificação de microfone em uso)."), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(traduz("Alinhamento"), fontWeight = FontWeight.Bold)
        // A saída muda quando a pessoa conecta ou tira o fone: lê de novo enquanto a aba está aberta.
        LaunchedEffect(Unit) { while (true) { if (modelo.gravando == null && !modelo.calibrando) modelo.atualizarRota(); delay(2000) } }
        val rota = modelo.rota
        Text(traduz("Saída agora: {0}", (rota?.nome ?: "—").toString()), fontSize = 13.sp)
        Text(modelo.atrasoDaRotaMs?.let { traduz("Calibrada: as tomadas por esta saída voltam {0} ms para ficar no tempo do que você ouve.", "%.1f".format(it)) }
            ?: traduz("Ainda não calibrada. Os relógios do Android alinham quase tudo, mas o fone (principalmente Bluetooth) e o próprio aparelho deixam alguns milissegundos de atraso: calibre uma vez para cada fone."), fontSize = 13.sp)
        Text(traduz("Calibrar: toque em Calibrar esta saída e, com fone, bata palmas forte junto com cada um dos 12 cliques. Sem fone, deixe o celular tocar os cliques perto do microfone, em silêncio."), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = modelo::calibrar, enabled = modelo.entrada != null && !modelo.calibrando && modelo.gravando == null) { Text(if (modelo.calibrando) traduz("Calibrando…") else traduz("Calibrar esta saída")) }
            if (modelo.atrasoDaRotaMs != null) TextButton(onClick = modelo::esquecerCalibracao) { Text(traduz("Esquecer")) }
        }
        Text(traduz("Correção manual deste projeto (soma à calibração):"), fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { modelo.mudar("ajuste") { p -> p.copy(latencia = p.latencia.copy(ajuste = (p.latencia.ajuste ?: 0.0) - p.taxa / 1000.0)) } }) { Text(traduz("−1 ms")) }
            OutlinedButton(onClick = { modelo.mudar("ajuste") { p -> p.copy(latencia = p.latencia.copy(ajuste = (p.latencia.ajuste ?: 0.0) + p.taxa / 1000.0)) } }) { Text(traduz("+1 ms")) }
        }
        Text(traduz("Correção manual: {0} ms", ("%.0f".format((projeto.latencia.ajuste ?: 0.0) * 1000 / projeto.taxa)).toString()), fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            var monitor by remember { mutableStateOf(false) }
            Checkbox(monitor, { monitor = it; modelo.monitorarParado(it) }); Text(traduz("Ouvir a entrada com o transporte parado"))
        }
        Text(traduz("Contagem e punch"), fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0, 1, 2).forEach { c -> FilterChip(projeto.contagem.toInt() == c, { modelo.mudar { p -> p.copy(contagem = c.toDouble()) } }, { Text(if (c == 0) traduz("Sem contagem") else traduz(if (c == 1) "{0} compasso" else "{0} compassos", c)) }) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(projeto.punch.ligado, { l -> modelo.mudar { p -> p.copy(punch = p.punch.copy(ligado = l && p.loop.fim > p.loop.inicio, entrada = p.loop.inicio, saida = p.loop.fim)) } }, enabled = projeto.loop.fim > projeto.loop.inicio)
            Text(traduz("Gravar só dentro da região do loop (punch)"))
        }
        Text(traduz("Volume do metrônomo: {0} dB", (projeto.metronomo.volumeDb.roundToLong()).toString()), fontSize = 12.sp)
        AjusteDaMusica("Volume do metrônomo", projeto.metronomo.volumeDb, -40.0, 6.0, Musica.PASSO_METRONOMO_DB) { v -> modelo.mudar("metro") { p -> p.copy(metronomo = p.metronomo.copy(volumeDb = v)) } }
    }
}

@Composable
private fun AbaDoMixer(modelo: MusicaViewModel, projeto: ProjetoMusical) {
    LazyRow(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(projeto.faixas.filter { it.oculta != true }, key = { it.id }) { f ->
            Canal(f.nome, cor(f.cor), f.ganhoDb, f.pan, modelo.medidores[f.id], { v -> modelo.mudarFaixa(f.id, "vol-${f.id}") { it.copy(ganhoDb = v) } }, { v -> modelo.mudarFaixa(f.id, "pan-${f.id}") { it.copy(pan = v) } }) {
                Row { FilterChip(f.solo, { modelo.mudarFaixa(f.id) { it.copy(solo = !it.solo) } }, { Text("S") }); FilterChip(f.mudo, { modelo.mudarFaixa(f.id) { it.copy(mudo = !it.mudo) } }, { Text("M") }) }
                Text(traduz("L {0} dB", ("%.1f".format(f.ajusteEsquerdoDb)).toString()), fontSize = 11.sp)
                AjusteDaMusica("Ajuste do canal esquerdo de ${f.nome}", f.ajusteEsquerdoDb, Musica.AJUSTE_MINIMO_DB, Musica.AJUSTE_MAXIMO_DB, Musica.PASSO_AJUSTE_DB) { v -> modelo.mudarFaixa(f.id, "l-${f.id}") { it.copy(ajusteEsquerdoDb = v) } }
                Text(traduz("R {0} dB", ("%.1f".format(f.ajusteDireitoDb)).toString()), fontSize = 11.sp)
                AjusteDaMusica("Ajuste do canal direito de ${f.nome}", f.ajusteDireitoDb, Musica.AJUSTE_MINIMO_DB, Musica.AJUSTE_MAXIMO_DB, Musica.PASSO_AJUSTE_DB) { v -> modelo.mudarFaixa(f.id, "r-${f.id}") { it.copy(ajusteDireitoDb = v) } }
                projeto.barramentos.forEach { b ->
                    val envio = f.envios.firstOrNull { it.barramento == b.id }
                    Text("→ ${b.nome}: ${envio?.let { "${it.nivelDb.roundToLong()} dB" } ?: "desligado"}", fontSize = 11.sp)
                    AjusteDaMusica("Envio de ${f.nome} para ${b.nome}", envio?.nivelDb ?: -61.0, -61.0, 6.0, Musica.PASSO_ENVIO_DB, valorNumerico = if ((envio?.nivelDb ?: -61.0) <= -61.0) "desl." else textoDoValor(envio?.nivelDb ?: -61.0, -61.0, 6.0) + " dB") { v ->
                        modelo.mudarFaixa(f.id, "envio-${f.id}-${b.id}") { t ->
                            t.copy(envios = if (v <= -61.0) t.envios.filter { it.barramento != b.id } else if (envio == null) t.envios + Envio(b.id, v) else t.envios.map { if (it.barramento == b.id) it.copy(nivelDb = v) else it })
                        }
                    }
                }
            }
        }
        items(projeto.barramentos, key = { it.id }) { b ->
            Canal(b.nome, Color(0xFF00ACC1), b.ganhoDb, b.pan, modelo.medidores[b.id], { v -> modelo.mudar("vol-${b.id}") { p -> p.copy(barramentos = p.barramentos.map { if (it.id == b.id) it.copy(ganhoDb = v) else it }) } }, { v -> modelo.mudar("pan-${b.id}") { p -> p.copy(barramentos = p.barramentos.map { if (it.id == b.id) it.copy(pan = v) else it }) } }) {
                FilterChip(b.mudo, { modelo.mudar { p -> p.copy(barramentos = p.barramentos.map { if (it.id == b.id) it.copy(mudo = !it.mudo) else it }) } }, { Text("M") })
            }
        }
        item {
            Canal("Master", Color(0xFFFFC107), projeto.master.ganhoDb, 0.0, modelo.medidores["master"], { v -> modelo.mudar("vol-master") { p -> p.copy(master = p.master.copy(ganhoDb = v)) } }, null) {
                OutlinedButton(onClick = { modelo.mudar { p -> p.copy(barramentos = p.barramentos + br.com.smellsliketech.converter.musica.Barramento(novoId("bus"), "Bus ${p.barramentos.size + 1}")) } }) { Text(traduz("+ Barramento")) }
            }
        }
    }
}

@Composable
private fun Canal(nome: String, corDoCanal: Color, ganhoDb: Double, pan: Double, medidor: FloatArray?, volume: (Double) -> Unit, mudarPan: ((Double) -> Unit)?, extra: @Composable () -> Unit) {
    Card(Modifier.width(210.dp).border(2.dp, corDoCanal, RoundedCornerShape(12.dp)).semantics { contentDescription = traduz("Canal {0}", nome) }) {
        Column(Modifier.padding(8.dp)) {
            Text(nome, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(Modifier.height(8.dp).fillMaxWidth()) {
                Box(Modifier.weight(nivel(medidor?.get(0) ?: 0f).coerceAtLeast(0.001f)).height(8.dp).background(Color(0xFF43A047)))
                Spacer(Modifier.weight((1 - nivel(medidor?.get(0) ?: 0f)).coerceAtLeast(0.001f)))
            }
            Text(traduz("Volume {0}", (Musica.volumeParaPercentual(ganhoDb)).toString()), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            AjusteDaMusica("Volume de $nome", Musica.volumeParaPercentual(ganhoDb).toDouble(), 0.0, 100.0, 1.0, valorNumerico = "${Musica.volumeParaPercentual(ganhoDb)}%") { volume(Musica.percentualParaVolume(it)) }
            if (mudarPan != null) {
                Text(traduz("Pan {0}", (Musica.textoDoPan(pan)).toString()), fontSize = 12.sp)
                AjusteDaMusica("Pan de $nome", pan, -100.0, 100.0, Musica.PASSO_PAN, valorNumerico = Musica.textoDoPan(pan)) { mudarPan(it) }
            }
            extra()
        }
    }
}

@Composable
private fun AbaDeEfeitos(modelo: MusicaViewModel, projeto: ProjetoMusical) {
    EditorDeEfeitosMusicais(projeto, modelo.alvoDeEfeitos, { modelo.alvoDeEfeitos = it }) { juntar, f -> modelo.mudar(juntar, f) }
}

/**
 * O editor da cadeia de efeitos de um projeto musical: o do estúdio e o das ferramentas de
 * separar faixas do conversor. `rolar` falso quando ele fica dentro de uma tela que já rola.
 */
@Composable
internal fun EditorDeEfeitosMusicais(
    projeto: ProjetoMusical,
    alvo: String,
    escolherAlvo: (String) -> Unit,
    rolar: Boolean = true,
    mudarProjeto: (String?, (ProjetoMusical) -> ProjetoMusical) -> Unit,
) {
    val alvos = projeto.faixas.map { it.id to "Faixa: ${it.nome}" } + projeto.barramentos.map { it.id to "Barramento: ${it.nome}" } + ("master" to "Master")
    fun cadeia(p: ProjetoMusical) = if (alvo == "master") p.master.efeitos else p.faixas.firstOrNull { it.id == alvo }?.efeitos ?: p.barramentos.firstOrNull { it.id == alvo }?.efeitos ?: emptyList()
    fun trocar(juntar: String? = null, f: (List<EfeitoMusical>) -> List<EfeitoMusical>) = mudarProjeto(juntar) { p ->
        if (alvo == "master") p.copy(master = p.master.copy(efeitos = f(p.master.efeitos)))
        else p.copy(faixas = p.faixas.map { if (it.id == alvo) it.copy(efeitos = f(it.efeitos)) else it }, barramentos = p.barramentos.map { if (it.id == alvo) it.copy(efeitos = f(it.efeitos)) else it })
    }
    var menuAlvo by remember { mutableStateOf(false) }
    var menuNovo by remember { mutableStateOf(false) }
    var verCadeias by rememberSaveable { mutableStateOf(false) }
    val contexto = LocalContext.current
    val catalogo = remember(contexto) {
        contexto.assets.open("efeitos.json").bufferedReader().use { JSONObject(it.readText()) }
    }
    Column((if (rolar) Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp) else Modifier.fillMaxWidth()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // O alvo ocupa a linha toda e corta nomes longos; o botão de novo efeito fica sempre visível embaixo.
        Text(traduz("Efeitos de"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box(Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { menuAlvo = true }, Modifier.fillMaxWidth().semantics { contentDescription = traduz("Escolher onde ficam os efeitos") }) {
                Text(alvos.firstOrNull { it.first == alvo }?.second ?: "Master", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            DropdownMenu(menuAlvo, { menuAlvo = false }) { alvos.forEach { (id, rotulo) -> DropdownMenuItem(text = { Text(traduz(rotulo), maxLines = 2, overflow = TextOverflow.Ellipsis) }, onClick = { escolherAlvo(id); menuAlvo = false }) } }
        }
        Box(Modifier.fillMaxWidth()) {
            Button(onClick = { menuNovo = true }, Modifier.fillMaxWidth()) { Text(traduz("+ Efeito")) }
            DropdownMenu(menuNovo, { menuNovo = false }) {
                DspDaMusica.CATALOGO.forEach { d -> DropdownMenuItem(text = { Text("${d.grupo}: ${d.rotulo}") }, onClick = { menuNovo = false; trocar { it + DspDaMusica.novoEfeito(d.tipo, novoId("fx")) } }) }
            }
        }
        OutlinedButton(onClick = { verCadeias = !verCadeias }) { Text(traduz("Cadeias prontas")) }
        if (verCadeias) {
            val cadeias = catalogo.getJSONArray("cadeias")
            var grupoAnterior = ""
            repeat(cadeias.length()) { i ->
                val preset = cadeias.getJSONObject(i)
                val grupo = preset.getString("grupo")
                if (grupoAnterior != grupo) {
                    grupoAnterior = grupo
                    Text(traduz(grupo), fontWeight = FontWeight.SemiBold)
                    if (grupo == "Texturas de instrumento") {
                        Text(traduz("Use em solos de guitarra. Ajuste a transposição no clipe para escolher o registro."), fontSize = 13.sp)
                    }
                }
                TextButton(onClick = {
                    val etapas = preset.getJSONArray("efeitos")
                    trocar { lista -> lista + List(etapas.length()) { j ->
                        val etapa = etapas.getJSONObject(j)
                        val tipo = etapa.getString("tipo")
                        val efeito = DspDaMusica.novoEfeito(tipo, novoId("fx"))
                        DspDaMusica.definicao(tipo)!!.parametros.fold(efeito) { atual, parametro ->
                            if (etapa.has(parametro.id)) atual.com(parametro.id, etapa.getDouble(parametro.id)) else atual
                        }
                    } }
                }) { Text(traduz(preset.getString("nome"))) }
            }
        }
        val efeitos = cadeia(projeto)
        if (efeitos.isEmpty()) Text(traduz("Nenhum efeito aqui. A ordem conta: o sinal passa de cima para baixo. Os efeitos não têm atraso."), fontSize = 13.sp)
        efeitos.forEachIndexed { i, e ->
            val d = DspDaMusica.definicao(e.tipo) ?: return@forEachIndexed
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(e.estaLigado, { l -> trocar { lista -> lista.map { if (it.id == e.id) it.copy(ligado = l) else it } } })
                        Text(traduz(d.rotulo), Modifier.weight(1f), fontWeight = FontWeight.Bold)
                        TextButton(onClick = { trocar { l -> l.toMutableList().apply { if (i > 0) add(i - 1, removeAt(i)) } } }, enabled = i > 0) { Text("↑") }
                        TextButton(onClick = { trocar { l -> l.toMutableList().apply { if (i < size - 1) add(i + 1, removeAt(i)) } } }, enabled = i < efeitos.size - 1) { Text("↓") }
                        TextButton(onClick = { trocar { l -> l.filter { it.id != e.id } } }) { Text("✕") }
                    }
                    d.parametros.forEach { par ->
                        val v = DspDaMusica.parametro(e, par.id)
                        Text("${par.rotulo}: ${"%.2f".format(v)} ${par.unidade}", fontSize = 12.sp)
                        val passo = Musica.passoDoParametro(par.min, par.max, par.unidade)
                        AjusteDaMusica("${d.rotulo}: ${par.rotulo}", v, par.min, par.max, passo.passo, passo.relativo) { nv -> trocar("${e.id}-${par.id}") { l -> l.map { if (it.id == e.id) it.com(par.id, nv) else it } } }
                    }
                }
            }
        }
    }
}

/** Dublagem de um clipe (experimental): segue em segundo plano, com a edição livre. */
@Composable
private fun AbaDeDublar(modelo: MusicaViewModel, projeto: ProjetoMusical) {
    val clipes = projeto.faixas.flatMap { f -> f.clipes.filter { !it.mudo }.map { f to it } }
    var escolhido by rememberSaveable { mutableStateOf<String?>(null) }
    var opcoes by rememberSaveable { mutableStateOf("") }
    val alvo = clipes.firstOrNull { it.second.id == escolhido } ?: clipes.firstOrNull()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(traduz("Dublar para outro idioma (experimental)"), fontWeight = FontWeight.Bold)
        Text(traduz("Feita para podcasts, entrevistas e narrações: traduz as falas e cria as vozes, com a trilha original. A dublagem entra numa faixa nova e o clipe original fica mudo."), fontSize = 13.sp)
        br.com.smellsliketech.converter.dublagem.DublagensDosEstudios.de("musica")?.let { AndamentoDaDublagem(it) }
        if (alvo == null) {
            Text(traduz("Importe ou grave um áudio para dublar."))
            return@Column
        }
        clipes.forEach { (faixa, clipe) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(alvo.second.id == clipe.id, { escolhido = clipe.id })
                Text("${faixa.nome} · ${clipe.nome ?: traduz("Clipe")}", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        AjustesDaDublagem(android.net.Uri.fromFile(modelo.biblioteca.midia(projeto.id, alvo.second.midia)), opcoes, soAudio = true) { opcoes = it }
        Button(onClick = { modelo.dublar(alvo.first, alvo.second, opcoes) }, enabled = podeDublar(opcoes) && br.com.smellsliketech.converter.dublagem.DublagensDosEstudios.atual == null, modifier = Modifier.fillMaxWidth()) { Text(traduz("Dublar")) }
    }
}

@Composable
private fun AbaDeSeparar(modelo: MusicaViewModel, projeto: ProjetoMusical) {
    val clipes = projeto.faixas.flatMap { f -> f.clipes.filter { !it.mudo }.map { f to it } }
    var escolhido by rememberSaveable { mutableStateOf<String?>(null) }
    var modo by rememberSaveable { mutableStateOf("4") }
    var limpar by rememberSaveable { mutableStateOf(false) }
    var refinada by rememberSaveable { mutableStateOf(false) }
    var intensidade by rememberSaveable { mutableIntStateOf(0) }
    var roformer by rememberSaveable { mutableStateOf(false) }
    var rockEscolhido by rememberSaveable { mutableStateOf(modelo.biblioteca.prefereRockPrecision) }
    var dividirVoz by rememberSaveable { mutableStateOf(false) }
    var dividirGuitarra by rememberSaveable { mutableStateOf(false) }
    var ocultarAusentes by rememberSaveable { mutableStateOf(true) }
    var bateria by rememberSaveable { mutableIntStateOf(2) }
    val temRoFormer = br.com.smellsliketech.converter.musica.RoFormer.disponivel
    val rockDisponivel = remember(modelo.biblioteca, modelo.revisaoDosModelos) { modelo.biblioteca.rockPrecisionLocal }
    val temDueto = remember(modelo.biblioteca, modelo.revisaoDosModelos) { modelo.biblioteca.temEspecialistaRock("dueto") }
    val temGuitarra = remember(modelo.biblioteca, modelo.revisaoDosModelos) { modelo.biblioteca.temEspecialistaRock("guitarra") }
    val rock = rockEscolhido && temRoFormer
    val guitarraSeparada = rock && dividirGuitarra && temGuitarra
    val premium = rock || roformer && temRoFormer
    val baixado = if (rock) rockDisponivel else remember(premium, modelo.revisaoDosModelos) { modelo.biblioteca.modeloPronto(premium) }
    var confirmarExclusao by remember { mutableStateOf(false) }
    if (confirmarExclusao) AlertDialog(
        onDismissRequest = { confirmarExclusao = false },
        title = { Text(traduz("Excluir modelo baixado?")) },
        text = { Text(traduz("As faixas já criadas ficam no projeto. Você poderá baixar o modelo de novo.")) },
        confirmButton = { TextButton(onClick = { confirmarExclusao = false; modelo.alterarModelo(premium, true, rock) }) { Text(traduz("Excluir")) } },
        dismissButton = { TextButton(onClick = { confirmarExclusao = false }) { Text(traduz("Cancelar")) } },
    )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(traduz("Separar faixas por IA"), fontWeight = FontWeight.Bold)
        Text(traduz("Qualidade da separação"), fontWeight = FontWeight.Bold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(!premium, { roformer = false; rockEscolhido = false; modelo.biblioteca.prefereRockPrecision = false }, { Text(traduz("Rápido · 4 faixas (recomendado)")) }, enabled = modelo.andamento == null)
            FilterChip(premium && !rock, { roformer = true; rockEscolhido = false; modelo.biblioteca.prefereRockPrecision = false }, { Text(traduz("Qualidade máxima · 6 faixas (experimental)")) }, enabled = modelo.andamento == null && temRoFormer)
            FilterChip(rock, { rockEscolhido = true; modelo.biblioteca.prefereRockPrecision = true }, { Text(traduz("Rock · vozes e guitarras divididas")) },
                enabled = modelo.andamento == null && temRoFormer)
        }
        Text(traduz(if (rock) "Mega 53 INT8 · 175 MB no disco. Cada divisão selecionada acrescenta uma faixa. A execução local usa CPU."
            else if (premium) "Mega 53 INT8 · 97 MB no disco. Separa guitarra e piano, além de voz, bateria, baixo e resíduo. Pode melhorar voz e baixo. A qualidade da guitarra varia. No PC, 8 s de áudio levaram cerca de 2 min e atingiram 2,9 GiB de RAM. No celular, tempo e memória ainda variam por aparelho. Comece por um trecho curto."
            else "78 MB no disco. Mais leve. Separa voz e instrumental ou quatro faixas, com guitarra e piano em Outros. No PC, 8 s levaram cerca de 5 s e atingiram 0,5 GiB de RAM. A execução no celular pode demorar mais."), fontSize = 12.sp)
        Text(traduz("Motor {0}", if (rock) "Rock Precision (BS-RoFormer Mega 53)" else if (premium) "BS-RoFormer Mega 53" else "Spleeter"), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!temRoFormer) Text(traduz("O RoFormer exige o núcleo nativo e um processo Android de 64 bits."), fontSize = 12.sp)
        Text(traduz(if (baixado) "Baixado neste celular" else "Disponível para baixar"), fontSize = 12.sp)
        OutlinedButton(onClick = {
            if (baixado) confirmarExclusao = true else modelo.alterarModelo(premium, false, rock)
        }, enabled = modelo.andamento == null) {
            Text(traduz(if (baixado) "Excluir modelo baixado" else if (rock) "Baixar e instalar Rock Precision" else "Baixar modelo"))
        }
        if (rock) EspecialistasRock(modelo.biblioteca, modelo.revisaoDosModelos, modelo.andamento != null) { chave, excluir ->
            modelo.alterarModelo(premium, excluir = excluir, rock = true, especialista = chave)
        }
        if (clipes.isEmpty()) { Text(traduz("Importe ou grave um áudio primeiro.")); return@Column }
        val (faixa, clipe) = clipes.firstOrNull { it.second.id == escolhido } ?: clipes.first()
        Text(traduz("1. Escolha o áudio"), fontSize = 13.sp, fontWeight = FontWeight.Bold)
        // Uma linha por clipe: a faixa em cima, o clipe e a duração embaixo; nomes longos são cortados.
        clipes.forEach { (f, c) ->
            val marcado = c.id == clipe.id
            Card(
                Modifier.fillMaxWidth().clickable { escolhido = c.id }.semantics { contentDescription = traduz("Áudio {0}", f.nome) },
                border = if (marcado) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
            ) {
                Row(Modifier.padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(marcado, { escolhido = c.id })
                    Column(Modifier.weight(1f)) {
                        Text(f.nome, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${c.nome ?: "Clipe"} · ${"%.1f".format(c.duracao.toDouble() / projeto.taxa)} s", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        Text(traduz("2. Em quantas faixas"), fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (premium) Text(traduz("{0} faixas", (6 + (if (rock && dividirVoz) 1 else 0) + (if (guitarraSeparada) 1 else 0)).toString()))
            else SeparacaoDaMusica.MODOS.forEach { m -> FilterChip(modo == m.id, { modo = m.id }, { Text(traduz("{0} faixas", (m.faixas.size).toString())) }) }
        }
        val modoAtual = if (rock) br.com.smellsliketech.converter.musica.RoFormer.modoRock(dividirVoz, guitarraSeparada)
            else if (premium) br.com.smellsliketech.converter.musica.RoFormer.modo else SeparacaoDaMusica.modo(modo)!!
        if (rock) {
            Text(traduz("Recuperação de bateria"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Desligada", "Conservadora", "Equilibrada", "Máxima").forEachIndexed { i, nome ->
                    FilterChip(bateria == i, { bateria = i }, { Text(traduz(nome)) }, enabled = modelo.andamento == null)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) { Switch(dividirVoz, { dividirVoz = it }, enabled = modelo.andamento == null); Text(traduz("Separar primeira e segunda voz · {0}", (if (temDueto) "Dry Paint" else "Mega 53").toString())) }
            Row(verticalAlignment = Alignment.CenterVertically) { Switch(guitarraSeparada, { dividirGuitarra = it }, enabled = temGuitarra && modelo.andamento == null); Text(traduz("Separar guitarra base e solo")) }
            if (!temGuitarra) Text(
                if (modelo.biblioteca.suportaDryPaint) traduz("Baixe o modelo de guitarra base e solo para ativar esta divisão.")
                else "A divisão de guitarra com Dry Paint exige mais memória neste aparelho.",
                fontSize = 12.sp,
            )
            Row(verticalAlignment = Alignment.CenterVertically) { Switch(ocultarAusentes, { ocultarAusentes = it }); Text(traduz("Ocultar faixas provavelmente ausentes")) }
        }
        Text(traduz("{0}. As faixas novas entram com o nome do que são: {1}", (modoAtual.rotulo).toString(), (modoAtual.faixas.joinToString { Musica.nomeDaFaixaSeparada(it.rotulo, "…") }).toString()), fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(limpar, { limpar = it }, Modifier.semantics { contentDescription = traduz("Reduzir ruído nas faixas separadas") })
            Spacer(Modifier.width(8.dp))
            Text(traduz("Reduzir ruído nas faixas separadas"), Modifier.weight(1f))
        }
        Text(traduz("Tira o chiado e o ruído constante que a separação costuma deixar em cada faixa (mais útil na voz). Fica desligado se a música original já é limpa."), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!premium) AceleradorDoAparelho()
        if (NucleoNativo.disponivel) {
            // No RoFormer, o refino é o Wiener do núcleo; no Spleeter, a máscara refinada.
            val podeRefinar = !premium || NucleoNativo.temRefinoDeAgudos
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(refinada && podeRefinar, { refinada = it }, enabled = modelo.andamento == null && podeRefinar)
                Text(traduz("Refinar agudos (experimental)"), Modifier.padding(start = 8.dp))
            }
            Text(traduz(if (premium) "Refaz os agudos (acima de 8 kHz) de cada faixa pela energia de todas: menos pratos e chiado vazando na voz. A soma das faixas continua a música original."
                else "Divide a oitava de cima pela energia da mistura, em vez de repetir a média."), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(traduz("Restauração por instrumento ({0}%)", intensidade), fontSize = 13.sp)
            AjusteDaMusica("Intensidade da restauração", intensidade.toDouble(), 0.0, 100.0, 1.0, false) {
                intensidade = it.toInt()
            }
        }
        Button(onClick = { modelo.separar(faixa.id, clipe.id, modoAtual.id, limpar, refinada && NucleoNativo.disponivel && (!premium || NucleoNativo.temRefinoDeAgudos),
            if (NucleoNativo.disponivel) intensidade else 0, bateria, dividirVoz, ocultarAusentes, guitarraSeparada) },
            enabled = modelo.andamento == null && (!rock || rockDisponivel), modifier = Modifier.fillMaxWidth().semantics { contentDescription = traduz("Separar faixas") }) { Text(traduz("Separar")) }
        Text(if (premium) traduz("Pode haver vazamento entre faixas. A mistura original fica no projeto.") else traduz(SeparacaoDaMusica.AVISO), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(traduz("Os modelos são conferidos por SHA-256. O áudio é processado neste celular."), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(traduz("Separar músicas de outras pessoas não muda os direitos autorais delas: use em gravações suas ou que você tem direito de usar."), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AbaDeExportar(modelo: MusicaViewModel, projeto: ProjetoMusical, podeCriar: Boolean, abrirLicenca: () -> Unit, abrirNoPlayer: ((android.net.Uri, String) -> Unit)?) {
    var formato by rememberSaveable { mutableStateOf("wav-24") }
    var master by rememberSaveable { mutableStateOf("sem-alvo") }
    var cadaFaixa by rememberSaveable { mutableStateOf(false) }
    var soLoop by rememberSaveable { mutableStateOf(false) }
    var cauda by rememberSaveable { mutableStateOf(true) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(traduz("Formato"), fontWeight = FontWeight.Bold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { MasterDaMusica.FORMATOS.forEach { f -> FilterChip(formato == f.id, { formato = f.id }, { Text(traduz(f.rotulo)) }) } }
        Text(traduz("Master"), fontWeight = FontWeight.Bold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { MasterDaMusica.PRESETS.forEach { p -> FilterChip(master == p.id, { master = p.id }, { Text(traduz(p.rotulo)) }, enabled = !cadaFaixa) } }
        Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(cadaFaixa, { cadaFaixa = it }); Text(traduz("Cada faixa num arquivo (stems, sem o master)")) }
        Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(soLoop, { soLoop = it }, enabled = projeto.loop.fim > projeto.loop.inicio); Text(traduz("Só a região do loop")) }
        Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(cauda, { cauda = it }); Text(traduz("Incluir a cauda do reverb e do delay")) }
        Button(onClick = { if (podeCriar) modelo.exportar(formato, master, soLoop, cadaFaixa, cauda, null) else abrirLicenca() }, enabled = modelo.andamento == null, modifier = Modifier.semantics { contentDescription = traduz("Exportar música") }) { Text(traduz("Exportar para Downloads")) }
        modelo.exportados.forEachIndexed { idx, texto ->
            Text(traduz(texto), fontSize = 13.sp)
            if (abrirNoPlayer != null) {
                modelo.exportadosUris.getOrNull(idx)?.let { (nome, uri) ->
                    OutlinedButton(onClick = { abrirNoPlayer(uri, nome) }) { Text(traduz("Abrir no SLT Player")) }
                }
            }
        }
        Text(traduz("WAV de 16 e 24 bits leva dither; o float32 não. Nenhum alvo de volume é imposto: escolha o master pela finalidade e confira a medida."), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Barra de ajuste com − e + nas pontas: a barra para o gesto largo, os botões para o passo fino
 * (encaixado na grade do passo, ou relativo nas frequências). Ver Musica.ajusteFino.
 */
@Composable
internal fun AjusteDaMusica(descricao: String, valor: Double, de: Double, ate: Double, passo: Double, relativo: Boolean = false, rotulo: String? = null, valorTexto: String? = null, valorNumerico: String? = null, mudar: (Double) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (rotulo != null || valorTexto != null) Column(Modifier.width(if (valorTexto != null) 82.dp else 30.dp)) {
            if (rotulo != null) Text(traduz(rotulo), fontSize = 11.sp)
            if (valorTexto != null) Text(valorTexto, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontFamily = FontFamily.Monospace)
        }
        AcaoDoEditor(AcaoEditor.DIMINUIR, "Diminuir $descricao", habilitada = valor > de) { mudar(Musica.ajusteFino(valor, -1, passo, de, ate, relativo)) }
        Slider(valor.toFloat().coerceIn(de.toFloat(), ate.toFloat()), { mudar(it.toDouble()) }, Modifier.weight(1f).semantics { contentDescription = traduz(descricao) }, valueRange = de.toFloat()..ate.toFloat())
        AcaoDoEditor(AcaoEditor.ADICIONAR, "Aumentar $descricao", habilitada = valor < ate) { mudar(Musica.ajusteFino(valor, 1, passo, de, ate, relativo)) }
        // Sem texto próprio à esquerda, o número fica à direita: o usuário sempre vê quanto está aplicando.
        if (valorTexto == null) ValorDoAjuste(valorNumerico ?: textoDoValor(valor, de, ate))
    }
}

/**
 * A barra de rolagem da linha do tempo: o retângulo claro é a parte visível. Tocar ou arrastar leva
 * todas as faixas juntas para aquele ponto; a marca laranja é o cursor de reprodução.
 */
@Composable
private fun BarraDaLinhaDoTempo(rolagem: androidx.compose.foundation.ScrollState, cursorPx: Float) {
    val escopo = rememberCoroutineScope()
    var largura by remember { mutableIntStateOf(1) }
    val total = (rolagem.maxValue + rolagem.viewportSize).coerceAtLeast(1).toFloat()
    fun ir(fracao: Float, centralizar: Boolean) {
        val alvo = fracao * total - if (centralizar) rolagem.viewportSize / 2f else 0f
        escopo.launch { rolagem.scrollTo(alvo.toInt().coerceIn(0, rolagem.maxValue)) }
    }
    Box(Modifier.fillMaxWidth().height(28.dp).padding(vertical = 4.dp)
        .onSizeChanged { largura = it.width.coerceAtLeast(1) }
        .semantics { contentDescription = traduz("Rolar a linha do tempo") }
        .background(Color(0x22FFFFFF), RoundedCornerShape(6.dp))
        .pointerInput(Unit) { detectTapGestures { ir(it.x / largura, true) } }
        .pointerInput(Unit) {
            var inicio = 0
            detectHorizontalDragGestures(onDragStart = { inicio = rolagem.value }) { mudanca, d ->
                mudanca.consume()
                inicio = (inicio + d / largura * total).toInt().coerceIn(0, rolagem.maxValue)
                escopo.launch { rolagem.scrollTo(inicio) }
            }
        }) {
        Canvas(Modifier.fillMaxSize()) {
            val x = rolagem.value / total * size.width
            val w = (rolagem.viewportSize / total * size.width).coerceAtLeast(24.dp.toPx())
            drawRoundRect(Color(0x99FFFFFF), Offset(x.coerceAtMost(size.width - w), 0f), Size(w, size.height),
                androidx.compose.ui.geometry.CornerRadius(6.dp.toPx()))
            val c = cursorPx / total * size.width
            drawLine(Color(0xFFFF7A18), Offset(c, 0f), Offset(c, size.height), 2.dp.toPx())
        }
    }
}
