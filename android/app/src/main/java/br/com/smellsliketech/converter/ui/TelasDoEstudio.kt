package br.com.smellsliketech.converter.ui

import br.com.smellsliketech.converter.traduz
import br.com.smellsliketech.converter.traduzNumerada

import br.com.smellsliketech.converter.conversao.Repeticoes
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import br.com.smellsliketech.converter.conversao.ModeloWhisper
import br.com.smellsliketech.converter.conversao.ModelosWhisper
import br.com.smellsliketech.converter.conversao.Opcoes
import br.com.smellsliketech.converter.conversao.textoDoAndamento
import br.com.smellsliketech.converter.estudio.AudioExtra
import br.com.smellsliketech.converter.estudio.Clipe
import br.com.smellsliketech.converter.estudio.DesenhoDoTexto
import br.com.smellsliketech.converter.estudio.Estimativa
import br.com.smellsliketech.converter.estudio.Estudio
import br.com.smellsliketech.converter.estudio.EstudioViewModel
import br.com.smellsliketech.converter.estudio.Preset
import br.com.smellsliketech.converter.estudio.Projeto
import br.com.smellsliketech.converter.estudio.Qualidade
import br.com.smellsliketech.converter.estudio.Texto
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale

/**
 * O estúdio: primeiro o destino (a rede e o formato), depois o que exportar, e então o editor.
 * O mesmo projeto e as mesmas regras do site e do aplicativo para Windows (docs/estudio.md).
 */
@Composable
fun TelaDoEstudio(
    modelo: EstudioViewModel,
    podeExportar: Boolean,
    abrirLicenca: () -> Unit,
    abrirModelos: () -> Unit,
    voltar: () -> Unit,
    projetoInicial: String? = null,
    aoConsumirProjetoInicial: () -> Unit = {},
    envioDoPlayer: br.com.smellsliketech.converter.player.EnvioDoPlayer? = null,
    aoImportarDoPlayer: () -> Unit = {},
    abrirNoPlayer: ((Uri, String) -> Unit)? = null,
) {
    LaunchedEffect(projetoInicial) {
        val pid = projetoInicial
        if (!pid.isNullOrBlank()) {
            aoConsumirProjetoInicial()
            modelo.abrirProjetoDaBiblioteca(pid)
        }
    }
    var confirmarSaida by rememberSaveable { mutableStateOf(false) }
    val salvarESair = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri?.let { modelo.salvarProjeto(it); confirmarSaida = false; voltar() }
    }
    val pedirSaida = { confirmarSaida = true }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            when (modelo.etapa) {
                EstudioViewModel.Etapa.DESTINO -> {
                    BackHandler { if (modelo.projeto != null) modelo.etapa = EstudioViewModel.Etapa.EDITOR else voltar() }
                    EscolhaDoDestino(modelo, voltar = { if (modelo.projeto != null) modelo.etapa = EstudioViewModel.Etapa.EDITOR else voltar() })
                }
                EstudioViewModel.Etapa.SAIDA -> {
                    BackHandler { modelo.etapa = EstudioViewModel.Etapa.DESTINO }
                    EscolhaDaSaida(modelo.projeto?.saida) { modelo.escolherSaida(it) }
                }
                EstudioViewModel.Etapa.EDITOR -> {
                    BackHandler(onBack = pedirSaida)
                    Editor(modelo, podeExportar, abrirLicenca, abrirModelos, pedirSaida, envioDoPlayer, aoImportarDoPlayer, abrirNoPlayer)
                }
            }
        }
        modelo.ocupado?.let { texto -> Ocupado(texto, modelo.progresso, modelo.restante, modelo::cancelar) }
        modelo.erro?.let { mensagem ->
            AlertDialog(
                onDismissRequest = { modelo.erro = null },
                confirmButton = { TextButton(onClick = { modelo.erro = null }) { Text(traduz("Ok")) } },
                title = { Text(traduz("Não deu certo")) },
                text = { Text(traduzNumerada(mensagem)) },
            )
        }
        if (confirmarSaida) AlertDialog(
            onDismissRequest = { confirmarSaida = false },
            title = { Text(traduz("O que fazer com o projeto?")) },
            text = { Text(traduz("Salve uma cópia portátil antes de sair, descarte o projeto atual ou comece outro sem salvar.")) },
            confirmButton = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { salvarESair.launch("projeto.sltstudio") }) { Text(traduz("Salvar projeto e sair")) }
                    TextButton(onClick = { confirmarSaida = false; modelo.novoProjeto(); voltar() }) { Text(traduz("Sair sem salvar")) }
                    TextButton(onClick = { confirmarSaida = false; modelo.novoProjeto() }) { Text(traduz("Começar um novo sem salvar")) }
                }
            },
            dismissButton = { TextButton(onClick = { confirmarSaida = false }) { Text(traduz("Cancelar")) } },
        )
    }
}

// ==================== assistente ====================

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EscolhaDoDestino(modelo: EstudioViewModel, voltar: () -> Unit) {
    var personalizado by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            TextButton(onClick = voltar) { Text(traduz("← Voltar")) }
            Text(traduz("Estúdio de Vídeo"), style = MaterialTheme.typography.titleMedium)
            ProjetosDoEstudio(modelo)
            Text(traduz("Para onde é?"), fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
            Text(
                traduz("Escolha a rede e o formato: o estúdio já ajusta o tamanho do quadro e avisa se passar do tempo que ela costuma aceitar."),
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp,
            )
        }
        val grupos = modelo.presets.filter { it.id != "personalizado" }.groupBy { it.rede }
        grupos.forEach { (rede, lista) ->
            item(key = rede) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Rotulo(rede.uppercase(Locale.ROOT))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        lista.forEach { preset -> CartaoDoPreset(preset, selecionado = modelo.projeto?.destino == preset.id) { modelo.escolherDestino(preset.id) } }
                    }
                }
            }
        }
        item {
            OutlinedButton(onClick = { personalizado = true }, modifier = Modifier.fillMaxWidth()) { Text(traduz("Tamanho personalizado…")) }
            Text(traduz("Os limites das redes mudam; o estúdio só avisa, não impede."), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
    }
    if (personalizado) {
        var largura by remember { mutableStateOf("1080") }
        var altura by remember { mutableStateOf("1080") }
        val l = largura.toIntOrNull()
        val a = altura.toIntOrNull()
        val valido = l != null && a != null && l in 16..4096 && a in 16..4096
        AlertDialog(
            onDismissRequest = { personalizado = false },
            title = { Text(traduz("Tamanho do quadro")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(largura, { largura = it.filter(Char::isDigit).take(4) }, label = { Text(traduz("Largura (px)")) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(altura, { altura = it.filter(Char::isDigit).take(4) }, label = { Text(traduz("Altura (px)")) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Text(traduz("Entre 16 e 4096 pixels; números ímpares viram pares."), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                TextButton(enabled = valido, onClick = { personalizado = false; modelo.escolherDestino("personalizado", l, a) }) { Text(traduz("Usar")) }
            },
            dismissButton = { TextButton(onClick = { personalizado = false }) { Text(traduz("Cancelar")) } },
        )
    }
}

@Composable
private fun CartaoDoPreset(preset: Preset, selecionado: Boolean, escolher: () -> Unit) {
    Card(
        modifier = Modifier.clickable(onClick = escolher),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, if (selecionado) Cores.laranja else Cores.borda),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // Um retângulo na proporção do formato: em pé, quadrado ou deitado.
            val maior = maxOf(preset.largura, preset.altura).toFloat()
            Box(
                Modifier.size((26 * preset.largura / maior).dp, (26 * preset.altura / maior).dp)
                    .clip(RoundedCornerShape(3.dp)).background(if (selecionado) Cores.laranja else Cores.textoApagado),
            )
            Column {
                Text(traduz(preset.nome), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                val limite = preset.duracaoMaxima?.let { " · " + traduz("até {0}", Estudio.duracaoLegivel(it)) } ?: ""
                Text("${preset.largura}×${preset.altura}$limite", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun EscolhaDaSaida(atual: String?, escolher: (String) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text(traduz("O que você quer no fim?"), fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
            Text(traduz("Dá para trocar depois, na aba Exportar."), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
        }
        items(Estudio.SAIDAS, key = { it.id }) { saida ->
            Card(
                modifier = Modifier.fillMaxWidth().clickable { escolher(saida.id) },
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, if (saida.id == atual) Cores.laranja else Cores.borda),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("${traduz(saida.titulo)} · ${saida.extensao.uppercase(Locale.ROOT)}", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Text(traduz(saida.descricao), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

// ==================== editor ====================

private enum class AbaDoEstudio(val titulo: String) { CLIPES("Clipes"), CAMADAS("Camadas"), TEXTOS("Textos"), AUDIO("Áudio"), EXPORTAR("Exportar") }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Editor(modelo: EstudioViewModel, podeExportar: Boolean, abrirLicenca: () -> Unit, abrirModelos: () -> Unit,
    voltar: () -> Unit, envioDoPlayer: br.com.smellsliketech.converter.player.EnvioDoPlayer?, aoImportarDoPlayer: () -> Unit,
    abrirNoPlayer: ((Uri, String) -> Unit)?) {
    val projeto = modelo.projeto ?: return
    var aba by rememberSaveable { mutableStateOf(AbaDoEstudio.CLIPES) }
    var confirmarNovo by remember { mutableStateOf(false) }
    var menuSalvar by remember { mutableStateOf(false) }
    val preset = Estudio.preset(modelo.presets, projeto.destino)
    val adicionarMidias = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) modelo.adicionarMidias(uris) }

    val salvarProjeto = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { it?.let(modelo::salvarProjeto) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
      val alturaDaPrevia = maxHeight * .30f
      Column(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
        Previa(modelo, projeto, alturaDaPrevia, aba.name)
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AcaoDoEditor(AcaoEditor.CANCELAR, "Fechar ou salvar o projeto") { voltar() }
                Column(Modifier.weight(1f).clickable { modelo.etapa = EstudioViewModel.Etapa.DESTINO }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (preset == null || preset.id == "personalizado") traduz("Personalizado") else preset.titulo.replace(preset.nome, traduz(preset.nome)), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text(traduz("{0}×{1} · trocar", (projeto.largura).toString(), (projeto.altura).toString()), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                AcaoDoEditor(AcaoEditor.ADICIONAR, "Começar novo projeto") { confirmarNovo = true }
            }
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AbaDoEstudio.entries.forEach { opcao ->
                    val icone = when (opcao) {
                        AbaDoEstudio.CLIPES -> AcaoEditor.ENQUADRAR
                        AbaDoEstudio.TEXTOS -> AcaoEditor.TEXTO
                        AbaDoEstudio.AUDIO -> AcaoEditor.AUDIO
                        AbaDoEstudio.CAMADAS -> AcaoEditor.CAMADAS
                        AbaDoEstudio.EXPORTAR -> AcaoEditor.SALVAR
                    }
                    AcaoDoEditor(icone, opcao.titulo, selecionada = aba == opcao) { aba = opcao }
                }
            }
        }
        item { FaixasDoEstudio(modelo) {id,tipo ->
            when(tipo) {
                "camadas" -> {aba=AbaDoEstudio.CAMADAS;modelo.camadaAberta=id}
                "audio" -> {aba=AbaDoEstudio.AUDIO;modelo.audioAberto=id}
                else -> {aba=AbaDoEstudio.CLIPES;modelo.clipeAberto=id}
            }
        } }
        when (aba) {
            AbaDoEstudio.CLIPES -> {
                item {
                    Button(onClick = { adicionarMidias.launch(arrayOf("video/*", "image/*")) }, modifier = Modifier.fillMaxWidth()) { Text(traduz("Adicionar vídeos ou fotos")) }
                    ImportarDoPlayer(envioDoPlayer, habilitado = modelo.ocupado == null) { uri ->
                        val lease = br.com.smellsliketech.converter.player.CoordenadorDeHandoff.consumir("video-studio")
                        aoImportarDoPlayer()
                        modelo.adicionarMidias(listOf(uri), lease?.intervalo ?: envioDoPlayer?.intervalo)
                    }
                    if (projeto.clipes.isEmpty()) Dica(traduz("Os clipes tocam um depois do outro, na ordem da lista. Toque num clipe para cortar, enquadrar e ajustar o som."))
                }
                item { DublagemEmAndamento(modelo) }
                items(projeto.clipes, key = { it.id }) { clipe -> CartaoDoClipe(modelo, projeto, clipe, podeExportar, abrirLicenca) }
            }
            AbaDoEstudio.TEXTOS -> {
                item {
                    ControlesDeLegendas(modelo,podeExportar,abrirLicenca,abrirModelos)
                    Button(onClick = { modelo.adicionarTexto() }, enabled = projeto.clipes.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { Text(traduz("Adicionar texto")) }
                    FlowRow {
                        listOf("😀", "❤️", "🔥", "✨", "🎉", "👍").forEach { emoji ->
                            TextButton(enabled = projeto.clipes.isNotEmpty(), onClick = {
                                val id = modelo.adicionarTexto()
                                modelo.mudarTexto(id) { it.copy(texto = emoji, fonte = "padrao", contorno = null) }
                            }) { Text(emoji) }
                        }
                    }
                    if (projeto.clipes.isEmpty()) Dica(traduz("Adicione um vídeo ou foto antes: o texto aparece por cima deles."))
                }
                items(projeto.textos, key = { it.id }) { texto -> CartaoDoTexto(modelo, texto) }
            }
            AbaDoEstudio.AUDIO -> {
                item { NarracaoDoEstudio(modelo,podeExportar,abrirLicenca); BibliotecaOpenverse(modelo); CreditosOpenverse(modelo, projeto); BotaoDeAudio(modelo) }
                items(projeto.audios, key = { it.id }) { audio -> CartaoDoAudio(modelo, audio) }
            }
            AbaDoEstudio.CAMADAS -> item { PainelDeCamadasDoEstudio(modelo) }
            AbaDoEstudio.EXPORTAR -> item { ProjetosDoEstudio(modelo); PainelDeExportar(modelo, projeto, podeExportar, abrirLicenca, abrirModelos, abrirNoPlayer) }
        }
    }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            AcaoDoEditor(AcaoEditor.DESFAZER, "Desfazer alteração", habilitada = modelo.podeDesfazer) { modelo.desfazer() }
            AcaoDoEditor(AcaoEditor.REFAZER, "Refazer alteração", habilitada = modelo.podeRefazer) { modelo.refazer() }
            AcaoDoEditor(AcaoEditor.CANCELAR, "Fechar ou salvar o projeto") { voltar() }
            Box {
                AcaoDoEditor(AcaoEditor.SALVAR, "Salvar ou exportar", habilitada = projeto.clipes.isNotEmpty() || projeto.camadas.isNotEmpty() || projeto.textos.isNotEmpty() || projeto.audios.isNotEmpty()) { menuSalvar = true }
                DropdownMenu(expanded = menuSalvar, onDismissRequest = { menuSalvar = false }) {
                    DropdownMenuItem(text = { Text(traduz("Salvar projeto com mídias")) }, onClick = { menuSalvar = false; salvarProjeto.launch("projeto.sltstudio") })
                    DropdownMenuItem(text = { Text(traduz("Exportar vídeo…")) }, onClick = { menuSalvar = false; aba = AbaDoEstudio.EXPORTAR })
                }
            }
        }
      }
    }
    if (confirmarNovo) {
        AlertDialog(
            onDismissRequest = { confirmarNovo = false },
            title = { Text(traduz("Começar outro projeto?")) },
            text = { Text(traduz("O projeto atual e as cópias das mídias dentro do app serão apagados. Os arquivos originais e o que já foi exportado continuam onde estão.")) },
            confirmButton = { TextButton(onClick = { confirmarNovo = false; modelo.novoProjeto() }) { Text(traduz("Começar outro")) } },
            dismissButton = { TextButton(onClick = { confirmarNovo = false }) { Text(traduz("Cancelar")) } },
        )
    }
}

@Composable
private fun Previa(modelo: EstudioViewModel, projeto: Projeto, altura: Dp, secao: String) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.fillMaxWidth().height(altura).clip(RoundedCornerShape(10.dp)).background(Color.Black)
                .pointerInput(secao, modelo.camadaAberta, modelo.textoAberto, modelo.clipeAberto) {
                    var ultimoToque = 0L
                    var ultimoPonto = Offset.Unspecified
                    awaitEachGesture {
                        val primeiro = awaitFirstDown(requireUnconsumed = false)
                        var inclinar = primeiro.uptimeMillis - ultimoToque in 40..viewConfiguration.doubleTapTimeoutMillis &&
                            ultimoPonto.x.isFinite() && (primeiro.position - ultimoPonto).getDistance() < viewConfiguration.touchSlop * 4
                        var moveu = false
                        var multiplo = false
                        var soltura = primeiro.uptimeMillis
                        modelo.iniciarGesto()
                        try {
                            do {
                                val evento = awaitPointerEvent()
                                soltura = evento.changes.maxOf { it.uptimeMillis }
                                if ((evento.changes.first().position - primeiro.position).getDistance() > viewConfiguration.touchSlop) moveu = true
                                if (evento.changes.count { it.pressed } >= 2) {
                                    multiplo = true; inclinar = false
                                    val zoom = evento.calculateZoom()
                                    if (zoom != 1f) modelo.ampliarSelecionada(zoom, secao)
                                    evento.changes.forEach { it.consume() }
                                }
                                if (inclinar) {
                                    val pan = evento.calculatePan()
                                    modelo.inclinarSelecionada(pan.x / size.width, pan.y / size.height, secao)
                                    evento.changes.forEach { it.consume() }
                                } else if (!multiplo && moveu && secao in listOf("CLIPES", "CAMADAS", "TEXTOS")) {
                                    // Um dedo move o que está aberto, medido na área que a imagem ocupa (ContentScale.Fit).
                                    val pan = evento.calculatePan()
                                    val proporcao = projeto.largura.toFloat() / projeto.altura
                                    val largura = minOf(size.width.toFloat(), size.height * proporcao)
                                    modelo.moverSelecionada(pan.x / largura, pan.y / (largura / proporcao), secao)
                                    evento.changes.forEach { it.consume() }
                                }
                            } while (evento.changes.any { it.pressed })
                            ultimoToque = if (!moveu && !multiplo && soltura - primeiro.uptimeMillis < viewConfiguration.longPressTimeoutMillis) soltura else 0L
                            ultimoPonto = primeiro.position
                        } finally { modelo.terminarGesto() }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val quadro = modelo.previa
            if (projeto.clipes.isEmpty()) Text(traduz("Adicione vídeos ou fotos"), color = Cores.textoApagado, fontSize = 13.sp)
            else if (modelo.previaDireta) PlayerImediatoDoEstudio(modelo, projeto,
                Modifier.aspectRatio(projeto.largura.toFloat() / projeto.altura, matchHeightConstraintsFirst = projeto.altura > projeto.largura))
            else if (modelo.tocandoPrevia && modelo.previaMontada) modelo.videoDaPrevia?.let { video ->
                PlayerDaPreviaNaTela(modelo, video, Modifier.aspectRatio(projeto.largura.toFloat() / projeto.altura, matchHeightConstraintsFirst = projeto.altura > projeto.largura))
            }
            else if (quadro != null) Image(quadro.asImageBitmap(), contentDescription = traduz("Prévia do projeto"), contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            GuiasNaPrevia(modelo, projeto)
        }
        val total = modelo.total
        if (total > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tempo(modelo.instante), fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text(tempo(total), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DeslizanteComAjusteFino(valor = modelo.instante.toFloat(), mudar = { modelo.irPara(it.toDouble()) }, limites = 0f..total.toFloat(), passo = .1f, descricao = traduz("Instante do projeto"))
            // Player sempre à vista: início, −5 s, quadro anterior, tocar/pausar, próximo quadro, +5 s e
            // fim. Botões compactos (sem a largura mínima de 58 dp) para caber os sete num celular.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                val fps = projeto.fps.toDouble()
                BotaoDoPlayer("⏮", "Voltar ao início") { modelo.pular(0.0) }
                BotaoDoPlayer("−5s", "Voltar 5 segundos") { modelo.pular(modelo.instante - 5) }
                BotaoDoPlayer("◀|", "Quadro anterior") { modelo.quadro(-1) }
                Button({ modelo.tocarOuPausar() }, contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier.defaultMinSize(minWidth = 1.dp, minHeight = 36.dp)) { Text(if (modelo.tocandoPrevia) traduz("❚❚ Pausar") else traduz("▶ Tocar"), fontSize = 14.sp) }
                BotaoDoPlayer("|▶", "Próximo quadro") { modelo.quadro(1) }
                BotaoDoPlayer("+5s", "Avançar 5 segundos") { modelo.pular(modelo.instante + 5) }
                BotaoDoPlayer("⏭", "Ir para o fim") { modelo.pular(total - 1 / fps) }
            }
            Text(
                when {
                    modelo.previaDireta -> "Reprodução direta do vídeo, sem esperar."
                    modelo.previaMontada -> "Prévia leve pronta (baixa resolução): é só tocar."
                    else -> "Com efeitos, o play monta antes uma prévia leve (baixa resolução): ${Estimativa.legivel(Estimativa.segundos(projeto, Qualidade.PREVIA, modelo.velocidade))}."
                },
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

/**
 * As linhas encaixadas, por cima da prévia: piscam três vezes, vibram quando uma linha nova
 * encaixa e somem depois de um instante, como no criador de figurinhas.
 */
@Composable
private fun GuiasNaPrevia(modelo: EstudioViewModel, projeto: Projeto) {
    val guias = modelo.guias
    if (guias.isEmpty()) return
    val vibrar = androidx.compose.ui.platform.LocalHapticFeedback.current
    var visivel by remember { mutableStateOf(true) }
    androidx.compose.runtime.LaunchedEffect(guias) {
        vibrar.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
        repeat(6) { visivel = it % 2 == 0; kotlinx.coroutines.delay(150) }
        visivel = true
        kotlinx.coroutines.delay(600)
        modelo.apagarGuias()
    }
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
        if (!visivel) return@Canvas
        val proporcao = projeto.largura.toFloat() / projeto.altura
        val largura = minOf(size.width, size.height * proporcao)
        val altura = largura / proporcao
        val esquerda = (size.width - largura) / 2
        val topo = (size.height - altura) / 2
        guias.forEach { g ->
            val cor = if (g.tipo == "camada") Color(0xFF3DD6FF) else Color(0xFFFF3D9A)
            if (g.vertical) {
                val x = esquerda + g.posicao.toFloat() * largura
                drawLine(cor, Offset(x, topo), Offset(x, topo + altura), strokeWidth = 2.dp.toPx())
            } else {
                val y = topo + g.posicao.toFloat() * altura
                drawLine(cor, Offset(esquerda, y), Offset(esquerda + largura, y), strokeWidth = 2.dp.toPx())
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun CartaoDoClipe(modelo: EstudioViewModel, projeto: Projeto, clipe: Clipe, podeExportar: Boolean, abrirLicenca: () -> Unit) {
    val aberto = modelo.clipeAberto == clipe.id
    val indice = projeto.clipes.indexOf(clipe)
    val info = modelo.infos[clipe.arquivo]
    Painel {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { modelo.clipeAberto = if (aberto) null else clipe.id }) {
            Column(Modifier.weight(1f)) {
                Text("${indice + 1}. ${info?.nome ?: if (clipe.ehImagem) "Foto" else "Vídeo"}", fontSize = 14.sp, maxLines = 1)
                Text(
                    "${if (clipe.ehImagem) "Foto" else "Vídeo"} · ${tempo(Estudio.duracaoDoClipe(clipe))} · ${Estudio.AJUSTES.first { it.id == clipe.ajuste }.titulo}" +
                        if (clipe.mudo == true) " · sem som" else "",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { modelo.moverClipe(clipe.id, -1) }, enabled = indice > 0) { Text("↑") }
            TextButton(onClick = { modelo.moverClipe(clipe.id, 1) }, enabled = indice < projeto.clipes.lastIndex) { Text("↓") }
            TextButton(onClick = { modelo.removerClipe(clipe.id) }) { Text("✕") }
        }
        if (!aberto) return@Painel
        TextButton({ runCatching {
            modelo.mudarProjeto { br.com.smellsliketech.converter.estudio.Criacao.dividirClipe(it, clipe.id, modelo.instante, java.util.UUID.randomUUID().toString()) }
        }.onFailure { modelo.erro = it.message } }) { Text(traduz("Dividir clipe no cursor")) }
        if (!clipe.ehImagem && info?.temAudio != false) DublarClipe(modelo, clipe, podeExportar, abrirLicenca)
        ControlesDeTransformacao(clipe.transformacao, duracao=Estudio.duracaoDoClipe(clipe), medidas = modelo.medidasDoQuadro,
            enquadrar = { ajuste -> modelo.mudarClipe(clipe.id) { it.copy(ajuste = ajuste) } },
            mostrarGuias = { modelo.mostrarGuias(modelo.medidasDoQuadro, it) }) { valor -> modelo.mudarClipe(clipe.id) { it.copy(transformacao = valor) } }
        if (clipe.ehImagem) {
            Text(traduz("Na tela por {0} s", (decimal1(clipe.duracao ?: Estudio.DURACAO_PADRAO_DA_IMAGEM)).toString()), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            DeslizanteComAjusteFino(valor = (clipe.duracao ?: Estudio.DURACAO_PADRAO_DA_IMAGEM).toFloat(), limites = 0.5f..15f,
                mudar = { valor -> modelo.mudarClipe(clipe.id) { it.copy(duracao = Math.round(valor * 10) / 10.0) } }, passo = .1f, descricao = traduz("Duração do clipe"))
        } else {
            Text(traduz("Trecho do vídeo"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            PreviaDoTrecho(Uri.fromFile(File(clipe.arquivo)), video = true, opcoes = Opcoes("mp4", inicioSegundos = clipe.inicio ?: 0.0, fimSegundos = clipe.fim ?: info?.duracao ?: 0.0),
                aoEscolherInstante = { modelo.mostrarInstanteDoClipe(clipe.id, it) }) { opcoes ->
                val fim = if (opcoes.fimSegundos > opcoes.inicioSegundos) opcoes.fimSegundos else (info?.duracao ?: opcoes.inicioSegundos + 1)
                modelo.mudarClipe(clipe.id) { it.copy(inicio = opcoes.inicioSegundos, fim = fim) }
            }
        }
        Text(traduz("Enquadramento"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Estudio.AJUSTES.forEach { ajuste ->
                FilterChip(selected = clipe.ajuste == ajuste.id, onClick = { modelo.mudarClipe(clipe.id) { it.copy(ajuste = ajuste.id) } }, label = { Text(traduz(ajuste.titulo), fontSize = 12.sp) })
            }
        }
        Text(traduz(Estudio.AJUSTES.first { it.id == clipe.ajuste }.descricao), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if(!clipe.ehImagem) {
            Text(traduz("Velocidade: {0}×", (String.format(Locale.ROOT,"%.2f",clipe.velocidade)).toString()),fontSize=12.sp)
            DeslizanteComAjusteFino(valor =clipe.velocidade.toFloat(),limites =.25f..4f,mudar ={v->modelo.mudarClipe(clipe.id) {it.copy(velocidade=Math.round(v*100)/100.0)}}, passo = .01f, descricao = traduz("Velocidade"))
        }
        if(projeto.clipes.lastOrNull()?.id!=clipe.id) {
            Text(traduz("Transição para o próximo clipe"),fontSize=12.sp)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                listOf("corte" to "Corte seco","fade" to "Fade pelo preto","dissolver" to "Dissolver","deslizar" to "Deslizar","zoom" to "Zoom").forEach {(id,titulo)->
                    FilterChip(selected=(clipe.transicao?.tipo?:"corte")==id,onClick={modelo.mudarClipe(clipe.id) {it.copy(transicao=br.com.smellsliketech.converter.estudio.Transicao(id,it.transicao?.duracao?:.5))}},label={Text(traduz(titulo),fontSize=12.sp)})
                }
            }
            clipe.transicao?.takeIf {it.tipo!="corte"}?.let {t->
                Text(traduz("Duração da transição: {0} s", (t.duracao).toString()),fontSize=12.sp)
                DeslizanteComAjusteFino(valor =t.duracao.toFloat(),limites =.1f..5f,mudar ={v->modelo.mudarClipe(clipe.id) {it.copy(transicao=t.copy(duracao=Math.round(v*10)/10.0))}}, passo = .1f, descricao = traduz("Duração da transição"))
                Dica(traduz("Limitada à metade dos clipes vizinhos. O áudio acompanha a transição."))
            }
        }

        if (!clipe.ehImagem) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(traduz("Som do vídeo"), fontSize = 13.sp, modifier = Modifier.weight(1f))
                Switch(checked = clipe.mudo != true, onCheckedChange = { ligado -> modelo.mudarClipe(clipe.id) { it.copy(mudo = !ligado) } })
            }
            if (clipe.mudo != true) {
                Text(traduz("Volume: {0}%", (((clipe.volume ?: 1.0) * 100).toInt()).toString()), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                DeslizanteComAjusteFino(valor = (clipe.volume ?: 1.0).toFloat(), limites = 0f..2f, mudar = { v -> modelo.mudarClipe(clipe.id) { it.copy(volume = Math.round(v * 100) / 100.0) } }, passo = .01f, descricao = traduz("Volume do clipe"))
            }
        }
    }
}

private val CORES_DO_TEXTO = listOf("#FFFFFF", "#000000", "#FFD54A", "#FF7A18", "#E53935", "#43A047", "#1E88E5", "#8E24AA")

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun CartaoDoTexto(modelo: EstudioViewModel, texto: Texto) {
    val aberto = modelo.textoAberto == texto.id
    val total = modelo.total
    Painel {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { modelo.textoAberto = if (aberto) null else texto.id }) {
            Column(Modifier.weight(1f)) {
                Text(texto.texto.ifBlank { "(vazio)" }, fontSize = 14.sp, maxLines = 1)
                Text("${tempo(texto.inicio)} → ${tempo(texto.fim)}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { modelo.removerTexto(texto.id) }) { Text("✕") }
        }
        if (!aberto) return@Painel
        OutlinedTextField(texto.texto, { valor -> modelo.mudarTexto(texto.id) { it.copy(texto = valor.take(300)) } }, label = { Text(traduz("Texto")) }, modifier = Modifier.fillMaxWidth())
        Text(traduz("Fonte"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Estudio.FONTES.forEach { fonte -> FilterChip(selected = texto.fonte == fonte.id, onClick = { modelo.mudarTexto(texto.id) { it.copy(fonte = fonte.id) } }, label = { Text(fonte.nome, fontSize = 12.sp) }) }
        }
        Text(traduz("Cor"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CORES_DO_TEXTO.forEach { cor ->
                Box(
                    Modifier.size(32.dp).clip(CircleShape).background(Color(DesenhoDoTexto.cor(cor)!!))
                        .then(if (texto.cor.equals(cor, ignoreCase = true)) Modifier.padding(2.dp).background(Cores.laranja, CircleShape).padding(3.dp).background(Color(DesenhoDoTexto.cor(cor)!!), CircleShape) else Modifier)
                        .clickable { modelo.mudarTexto(texto.id) { it.copy(cor = cor) } },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(traduz("Contorno"), fontSize = 13.sp, modifier = Modifier.weight(1f))
            Switch(checked = texto.contorno != null, onCheckedChange = { ligado -> modelo.mudarTexto(texto.id) { it.copy(contorno = if (ligado) (if (it.cor.equals("#000000", true)) "#FFFFFF" else "#000000") else null) } })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(traduz("Caixa de fundo"), fontSize = 13.sp, modifier = Modifier.weight(1f))
            Switch(checked = texto.caixa != null, onCheckedChange = { ligado -> modelo.mudarTexto(texto.id) { it.copy(caixa = if (ligado) "#000000AA" else null) } })
        }
        Text(traduz("Tamanho"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        DeslizanteComAjusteFino(valor = texto.tamanho.toFloat(), limites = 0.03f..0.16f, mudar = { v -> modelo.mudarTexto(texto.id) { it.copy(tamanho = Math.round(v * 1000) / 1000.0) } }, passo = .001f, descricao = traduz("Tamanho do texto"))
        Text(traduz("Posição"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Em cima" to 0.15, "No meio" to 0.5, "Embaixo" to 0.85).forEach { (rotulo, y) ->
                FilterChip(selected = kotlin.math.abs(texto.y - y) < 0.01, onClick = { modelo.mudarTexto(texto.id) { it.copy(y = y, x = 0.5) } }, label = { Text(traduz(rotulo), fontSize = 12.sp) })
            }
        }
        Text(traduz("Altura: {0}%", ((texto.y * 100).toInt()).toString()), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        DeslizanteComAjusteFino(valor = texto.y.toFloat(), limites = 0f..1f, mudar = { v -> modelo.mudarTexto(texto.id) { it.copy(y = Math.round(v * 100) / 100.0) } }, passo = .01f, descricao = traduz("Posição vertical do texto"))
        ControlesDeTransformacao(texto.transformacao, permitirRecorte = false, duracao=texto.fim-texto.inicio, medidas = modelo.medidasDoQuadro,
            mostrarGuias = { modelo.mostrarGuias(modelo.medidasDoQuadro, it) }) { valor -> modelo.mudarTexto(texto.id) { it.copy(transformacao = valor) } }
        if (total > 0) {
            Text(traduz("Aparece de {0} até {1}", (tempo(texto.inicio)).toString(), (tempo(texto.fim)).toString()), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            RangeSlider(
                value = texto.inicio.toFloat().coerceIn(0f, total.toFloat())..texto.fim.toFloat().coerceIn(0f, total.toFloat()),
                valueRange = 0f..total.toFloat(),
                onValueChange = { faixa -> modelo.mudarTexto(texto.id) { it.copy(inicio = Math.round(faixa.start * 10) / 10.0, fim = Math.round(faixa.endInclusive * 10) / 10.0) } },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { modelo.mudarTexto(texto.id) { it.copy(inicio = modelo.instante, fim = maxOf(it.fim, modelo.instante + 0.5)) } }) { Text(traduz("Começa aqui"), fontSize = 12.sp) }
                OutlinedButton(onClick = { modelo.mudarTexto(texto.id) { it.copy(fim = maxOf(modelo.instante, it.inicio + 0.5)) } }) { Text(traduz("Termina aqui"), fontSize = 12.sp) }
            }
        }
    }
}

@Composable
private fun BotaoDeAudio(modelo: EstudioViewModel) {
    val adicionar = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) modelo.adicionarAudio(uri) }
    Button(onClick = { adicionar.launch(arrayOf("audio/*")) }, modifier = Modifier.fillMaxWidth()) { Text(traduz("Adicionar música ou áudio")) }
    if (modelo.projeto?.audios.isNullOrEmpty()) Dica(traduz("A música toca por cima do som dos vídeos. Escolha o trecho, onde ela entra, o volume e o fade."))
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun CartaoDoAudio(modelo: EstudioViewModel, audio: AudioExtra) {
    val aberto = modelo.audioAberto == audio.id
    val info = modelo.infos[audio.arquivo]
    val duracaoDoArquivo = info?.duracao ?: audio.fim
    val total = modelo.total
    Painel {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { modelo.audioAberto = if (aberto) null else audio.id }) {
            Column(Modifier.weight(1f)) {
                Text(info?.nome ?: "Áudio", fontSize = 14.sp, maxLines = 1)
                Text(traduz("Trecho {0}–{1} · entra em {2} · {3}%", (tempo(audio.inicio)).toString(), (tempo(audio.fim)).toString(), (tempo(audio.entrada ?: 0.0)).toString(), (((audio.volume ?: 1.0) * 100).toInt()).toString()), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { modelo.removerAudio(audio.id) }) { Text("✕") }
        }
        if (!aberto) return@Painel
        Text(traduz("Trecho da música: {0} até {1}", (tempo(audio.inicio)).toString(), (tempo(audio.fim)).toString()), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val entrada = audio.entrada ?: 0.0
        val fim = entrada + audio.fim - audio.inicio
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(audio.mudo, { modelo.mudarAudio(audio.id) { it.copy(mudo = !it.mudo) } }, { Text(traduz("Silenciar")) })
            TextButton({ modelo.editarTrechoDeAudio(audio.id, true) }, enabled = modelo.instante - entrada >= .05 && fim - modelo.instante >= .05) { Text(traduz("Dividir no cursor")) }
            TextButton({ modelo.editarTrechoDeAudio(audio.id, false) }, enabled = fim < total) { Text(traduz("Repetir após o trecho")) }
        }
        RangeSlider(
            value = audio.inicio.toFloat()..audio.fim.toFloat().coerceAtMost(duracaoDoArquivo.toFloat()),
            valueRange = 0f..duracaoDoArquivo.toFloat().coerceAtLeast(0.2f),
            onValueChange = { faixa -> modelo.mudarAudio(audio.id) { it.copy(inicio = Math.round(faixa.start * 10) / 10.0, fim = Math.round(faixa.endInclusive * 10) / 10.0) } },
        )
        if (total > 0) {
            Text(traduz("Entra no vídeo em {0}", (tempo(audio.entrada ?: 0.0)).toString()), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            DeslizanteComAjusteFino(valor = (audio.entrada ?: 0.0).toFloat().coerceIn(0f, total.toFloat()), limites = 0f..total.toFloat(), mudar = { v -> modelo.mudarAudio(audio.id) { it.copy(entrada = Math.round(v * 10) / 10.0) } }, passo = .1f, descricao = traduz("Entrada do áudio"))
        }
        Text(traduz("Volume: {0}%", (((audio.volume ?: 1.0) * 100).toInt()).toString()), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        DeslizanteComAjusteFino(valor = (audio.volume ?: 1.0).toFloat(), limites = 0f..2f, mudar = { v -> modelo.mudarAudio(audio.id) { it.copy(volume = Math.round(v * 100) / 100.0) } }, passo = .01f, descricao = traduz("Volume do áudio"))
        Text(traduz("Fade de entrada e de saída"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0.0, 1.0, 2.0, 3.0).forEach { s -> FilterChip(selected = (audio.fadeEntrada ?: 0.0) == s, onClick = { modelo.mudarAudio(audio.id) { it.copy(fadeEntrada = s) } }, label = { Text(traduz("Entra {0} s", (decimal1(s)).toString()), fontSize = 12.sp) }) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0.0, 1.0, 2.0, 3.0).forEach { s -> FilterChip(selected = (audio.fadeSaida ?: 0.0) == s, onClick = { modelo.mudarAudio(audio.id) { it.copy(fadeSaida = s) } }, label = { Text(traduz("Sai {0} s", (decimal1(s)).toString()), fontSize = 12.sp) }) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PainelDeExportar(modelo: EstudioViewModel, projeto: Projeto, podeExportar: Boolean, abrirLicenca: () -> Unit, abrirModelos: () -> Unit, abrirNoPlayer: ((Uri, String) -> Unit)?) {
    val contexto = LocalContext.current
    val problemas = Estudio.problemas(projeto)
    val avisos = Estudio.avisos(projeto, modelo.presets)
    val instalados = remember(projeto.saida) { ModeloWhisper.entries.filter { ModelosWhisper.instalado(contexto, it) } }
    var modeloWhisper by rememberSaveable { mutableStateOf<String?>(null) }
    val escolhido = modeloWhisper?.takeIf { id -> instalados.any { it.id == id } } ?: instalados.firstOrNull { it.id == "small" }?.id ?: instalados.firstOrNull()?.id
    Painel {
        Text(traduz("Exportar como"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Estudio.SAIDAS.forEach { saida -> FilterChip(selected = projeto.saida == saida.id, onClick = { modelo.mudarProjeto { it.copy(saida = saida.id) } }, label = { Text(traduz(saida.titulo), fontSize = 12.sp) }) }
        }
        Text(Estudio.saida(projeto.saida)?.descricao ?: "", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("${projeto.largura}×${projeto.altura} · ${Estudio.duracaoLegivel(modelo.total)}", fontSize = 13.sp)
        if (projeto.saida == "imagem") {
            Text(traduz("Quadro em {0}", (tempo(projeto.quadro)).toString()), fontSize = 13.sp)
            OutlinedButton(onClick = { modelo.mudarProjeto { it.copy(quadro = modelo.instante) } }) { Text(traduz("Usar o ponto da prévia ({0})", (tempo(modelo.instante)).toString())) }
        }
        if (projeto.saida == "texto") {
            if (instalados.isEmpty()) {
                Text(traduz("Para transcrever, baixe um modelo do Whisper uma vez."), fontSize = 13.sp, color = Cores.amarelo)
                OutlinedButton(onClick = abrirModelos) { Text(traduz("Modelos de transcrição")) }
            } else {
                Text(traduz("Qualidade da transcrição"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    instalados.forEach { m -> FilterChip(selected = escolhido == m.id, onClick = { modeloWhisper = m.id }, label = { Text(traduz(m.rotulo), fontSize = 12.sp) }) }
                }
                instalados.firstOrNull { it.id == escolhido }?.let { m ->
                    Text("${traduz(m.porque)} · ${traduz("motor {0}", m.tecnico)}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (projeto.saida == "gif") {
            Text(traduz("Repetições"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Repeticoes.TODAS.forEach { vezes ->
                    FilterChip(selected = projeto.repeticoes == vezes, onClick = { modelo.mudarProjeto { it.copy(repeticoes = vezes) } }, label = { Text(traduzNumerada(Repeticoes.rotulo(vezes)), fontSize = 12.sp) })
                }
            }
        }
        if (projeto.saida in listOf("video", "gif", "imagem")) {
            // Cada qualidade com o tamanho final e o tempo estimado neste celular.
            Text(traduz("Qualidade"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Qualidade.TODAS.forEach { q -> FilterChip(selected = modelo.qualidade == q.id, onClick = { modelo.qualidade = q.id }, label = { Text(traduz(q.titulo), fontSize = 12.sp) }) }
            }
            Qualidade.TODAS.forEach { q ->
                val final = q.aplicar(projeto)
                Text(traduz("{0}: {1}×{2} · {3} Tempo estimado: {4}.", (q.titulo).toString(), (final.largura).toString(), (final.altura).toString(), (q.descricao).toString(), (Estimativa.legivel(Estimativa.segundos(projeto, q, modelo.velocidade))).toString()),
                    fontSize = 12.sp, color = if (modelo.qualidade == q.id) Cores.amarelo else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        problemas.forEach { Text("• ${traduzNumerada(it)}", fontSize = 13.sp, color = Cores.amarelo) }
        avisos.forEach { Text("• ${traduzNumerada(it)}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        val pronto = problemas.isEmpty() && (projeto.saida != "texto" || escolhido != null)
        Button(
            onClick = { if (podeExportar) modelo.exportar(escolhido ?: "small") else abrirLicenca() },
            enabled = pronto,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(traduz("Exportar {0}", (Estudio.saida(projeto.saida)?.titulo?.lowercase(Locale.ROOT) ?: "").toString())) }
        Dica(traduz("O resultado vai para a pasta Downloads/SmellsLikeTech."))
    }
    modelo.resultado?.let { resultado ->
        // Abre sozinho ao terminar a exportação; depois de fechar, o botão reabre.
        var aberto by remember(resultado.uri) { mutableStateOf(true) }
        if (aberto) ResultadoFinal(resultado, Estudio.preset(modelo.presets, projeto.destino), abrirNoPlayer) { aberto = false }
        else OutlinedButton(onClick = { aberto = true }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text(traduz("Ver o resultado de novo")) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ControlesDeLegendas(modelo: EstudioViewModel,podeExportar: Boolean,abrirLicenca: ()->Unit,abrirModelos: ()->Unit) {
    val contexto=LocalContext.current
    val instalados=ModeloWhisper.entries.filter {ModelosWhisper.instalado(contexto,it)}
    var escolhido by rememberSaveable {mutableStateOf("small")}
    val atual=instalados.firstOrNull {it.id==escolhido}?:instalados.firstOrNull()
    Dica(traduz("Legendas automáticas do áudio final. Após alterar cortes, velocidade ou transições, gere novamente. Revise textos e estilo antes de exportar."))
    if(instalados.isEmpty()) OutlinedButton(onClick=abrirModelos) {Text(traduz("Baixar modelo para legendar"))}
    else FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        instalados.forEach {m->FilterChip(selected=atual?.id==m.id,onClick={escolhido=m.id},label={Text(traduz(m.rotulo),fontSize=12.sp)})}
    }
    OutlinedButton(enabled=atual!=null && modelo.projeto?.clipes?.isNotEmpty()==true,onClick={if(podeExportar) modelo.gerarLegendas(atual!!.id) else abrirLicenca()}) {Text(traduz("Gerar legendas automáticas"))}
    Text(traduz("Estilo de todas as legendas"),fontSize=12.sp)
    FlowRow {
        listOf("Branca","Amarela","Com caixa").forEachIndexed {i,titulo->TextButton(onClick={modelo.mudarProjeto {p->p.copy(textos=p.textos.map {t->if(t.id.startsWith("legenda-")) t.copy(cor=if(i==1) "#FFD54A" else "#FFFFFF",contorno="#000000",caixa=if(i==2) "#000000B3" else null) else t})}}) {Text(traduz(titulo))}}
    }
}

// ==================== peças ====================

@Composable
private fun Ocupado(texto: String, progresso: Int?, restante: Int?, cancelar: () -> Unit) {
    val suave by animateFloatAsState((progresso ?: 0) / 100f, animationSpec = tween(400), label = traduz("progresso"))
    AlertDialog(
        onDismissRequest = {},
        confirmButton = { TextButton(onClick = cancelar) { Text(traduz("Cancelar")) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(traduz(texto))
                if (progresso != null) {
                    LinearProgressIndicator(progress = { suave }, modifier = Modifier.fillMaxWidth())
                    Text(textoDoAndamento(progresso, restante), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                AvisoDeBateria()
            }
        },
    )
}

/** A prévia em vídeo, num diálogo com os controles do próprio Android, repetindo. */
@Composable
private fun BotaoDoPlayer(texto: String, descricao: String, acao: () -> Unit) =
    TextButton(acao, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
        modifier = Modifier.defaultMinSize(minWidth = 1.dp, minHeight = 36.dp).semantics { contentDescription = descricao }) { Text(traduz(texto), fontSize = 14.sp) }

/**
 * A prévia leve tocando no lugar do quadro, a partir do instante do projeto; os controles
 * de baixo comandam o player e o instante acompanha a reprodução.
 */
@Composable
private fun PlayerDaPreviaNaTela(modelo: EstudioViewModel, video: File, modifier: Modifier) {
    var player by remember { mutableStateOf<VideoView?>(null) }
    AndroidView(
        factory = { contexto ->
            VideoView(contexto).apply {
                setOnPreparedListener { seekTo((modelo.instante * 1000).toInt()); start() }
                setOnCompletionListener { modelo.tocandoPrevia = false }
                setOnErrorListener { _, _, _ -> modelo.tocandoPrevia = false; true }
                setVideoURI(Uri.fromFile(video))
                player = this
            }
        },
        onRelease = { it.stopPlayback(); player = null },
        modifier = modifier,
    )
    // O instante segue o player; um salto (±5 s, início, fim) leva o player junto.
    LaunchedEffect(player) {
        var ultimo = modelo.instante
        while (true) {
            val v = player ?: break
            if (kotlin.math.abs(modelo.instante - ultimo) > .3) v.seekTo((modelo.instante * 1000).toInt())
            else if (v.isPlaying) modelo.avancarPlayer(v.currentPosition / 1000.0)
            ultimo = modelo.instante
            delay(100)
        }
    }
}

@Composable
private fun Painel(conteudo: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, Cores.borda)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = conteudo)
    }
}

@Composable
private fun Rotulo(texto: String) = Text(traduz(texto), color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)


/** "01:05,3": minutos, segundos e décimos, como no player do corte. */
private fun tempo(segundos: Double): String {
    val decimos = Math.round(segundos * 10).coerceAtLeast(0)
    return String.format(Locale.ROOT, "%02d:%02d,%d", decimos / 600, (decimos / 10) % 60, decimos % 10)
}

private fun decimal1(valor: Double) = if (valor == Math.floor(valor)) valor.toInt().toString() else String.format(Locale.ROOT, "%.1f", valor).replace('.', ',')

/** A dublagem em andamento, sem travar a edição, e o aviso de quando ela termina. */
@Composable
private fun DublagemEmAndamento(modelo: EstudioViewModel) {
    br.com.smellsliketech.converter.dublagem.DublagensDosEstudios.de("video")?.let { t -> Painel { AndamentoDaDublagem(t) } }
    modelo.avisoDaDublagem?.let { aviso ->
        Painel {
            Text(traduzNumerada(aviso), fontSize = 13.sp)
            TextButton({ modelo.avisoDaDublagem = null }) { Text(traduz("Ok")) }
        }
    }
}

/** Botão e ajustes da dublagem dentro do cartão do clipe. */
@Composable
private fun DublarClipe(modelo: EstudioViewModel, clipe: Clipe, podeExportar: Boolean, abrirLicenca: () -> Unit) {
    var aberto by remember(clipe.arquivo) { mutableStateOf(false) }
    var opcoes by rememberSaveable { mutableStateOf("") }
    val rodando = br.com.smellsliketech.converter.dublagem.DublagensDosEstudios.atual != null
    TextButton({ aberto = !aberto }, enabled = !rodando) { Text(traduz("Dublar este clipe para outro idioma")) }
    if (!aberto || rodando) return
    AjustesDaDublagem(Uri.fromFile(File(clipe.arquivo)), opcoes) { opcoes = it }
    Button({ if (podeExportar) { aberto = false; modelo.dublarClipe(clipe, opcoes) } else abrirLicenca() }, enabled = podeDublar(opcoes)) { Text(traduz("Dublar")) }
    Dica("O clipe é trocado quando a dublagem ficar pronta. Desfazer volta ao áudio original.")
}
