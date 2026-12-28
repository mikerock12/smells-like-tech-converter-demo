package br.com.smellsliketech.converter.ui

import br.com.smellsliketech.converter.traduzNumerada
import br.com.smellsliketech.converter.traduz

import br.com.smellsliketech.converter.conversao.Repeticoes
import android.app.Activity
import android.graphics.BitmapFactory
import android.graphics.Color as CorAndroid
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Slider
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import br.com.smellsliketech.converter.figurinhas.EstadoDoSom
import br.com.smellsliketech.converter.figurinhas.EfeitosDoSom
import br.com.smellsliketech.converter.figurinhas.PresetDoSom
import br.com.smellsliketech.converter.figurinhas.SomDaFigurinha
import br.com.smellsliketech.converter.figurinhas.Timbre
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.smellsliketech.converter.conversao.Opcoes
import br.com.smellsliketech.converter.conversao.textoDoAndamento
import br.com.smellsliketech.converter.estudio.Efeitos
import br.com.smellsliketech.converter.figurinhas.Edicao
import br.com.smellsliketech.converter.figurinhas.Figurinha
import br.com.smellsliketech.converter.figurinhas.FigurinhasViewModel
import br.com.smellsliketech.converter.figurinhas.Filtro
import br.com.smellsliketech.converter.figurinhas.Fonte
import br.com.smellsliketech.converter.figurinhas.Guias
import br.com.smellsliketech.converter.figurinhas.PacoteDeFigurinhas
import br.com.smellsliketech.converter.figurinhas.PosicaoDoTexto
import br.com.smellsliketech.converter.figurinhas.Regras
import br.com.smellsliketech.converter.figurinhas.TipoDaOrigem
import br.com.smellsliketech.converter.figurinhas.WhatsApp
import br.com.smellsliketech.converter.figurinhas.Mescla
import br.com.smellsliketech.converter.figurinhas.DisposicaoDoTexto
import br.com.smellsliketech.converter.figurinhas.FormaDoRecorte
import br.com.smellsliketech.converter.figurinhas.Recorte
import kotlin.math.roundToInt

private val CORES = listOf(
    CorAndroid.WHITE, CorAndroid.BLACK, 0xFFFF7A1A.toInt(), 0xFFFFD54A.toInt(), 0xFFE53935.toInt(),
    0xFF43A047.toInt(), 0xFF1E88E5.toInt(), 0xFF8E24AA.toInt(), 0xFFEC407A.toInt(),
)
private val EMOJIS = listOf("😀", "😂", "🤣", "😍", "😎", "😢", "😡", "🤔", "👍", "🙏", "🔥", "🎉", "❤️", "💀", "🥳", "😴")

/**
 * O gerador de figurinhas do WhatsApp: os pacotes guardados no app, o detalhe de um pacote e o
 * editor. Não salva nada em Downloads: a figurinha vai para um pacote, e o pacote vai para o
 * WhatsApp pela tela "Adicionar ao WhatsApp" do próprio WhatsApp.
 */
@Composable
fun TelaDasFigurinhas(modelo: FigurinhasViewModel, podeCriar: Boolean, abrirLicenca: () -> Unit, voltar: () -> Unit, abrirModelos: () -> Unit = {}) {
    val escolher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) modelo.abrir(uri)
    }
    val novaFigurinha = { if (podeCriar) escolher.launch(arrayOf("image/*", "video/*")) else abrirLicenca() }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            when {
                modelo.origem != null -> {
                    var confirmarSaida by rememberSaveable(modelo.origem) { mutableStateOf(false) }
                    val pedirSaida = { confirmarSaida = true }
                    BackHandler(onBack = pedirSaida)
                    EditorDeFigurinha(modelo, abrirModelos, pedirSaida)
                    if (confirmarSaida) ConfirmarSaidaDaEdicao(
                        continuar = { confirmarSaida = false },
                        sair = { confirmarSaida = false; modelo.fecharEditor() },
                    )
                }
                modelo.pacoteAberto != null -> {
                    BackHandler { modelo.pacoteAberto = null }
                    DetalheDoPacote(modelo, modelo.pacoteAberto!!, novaFigurinha) { pacote, figurinha ->
                        if (podeCriar) modelo.editar(pacote, figurinha) else abrirLicenca()
                    }
                }
                else -> {
                    BackHandler { voltar() }
                    ListaDePacotes(modelo, novaFigurinha, voltar)
                }
            }
            modelo.ocupado?.let { texto -> Ocupado(texto, modelo.progresso, modelo.restante, modelo::cancelar) }
            modelo.aviso?.let { texto ->
                AlertDialog(
                    onDismissRequest = { modelo.aviso = null },
                    confirmButton = { TextButton(onClick = { modelo.aviso = null }) { Text(traduz("Ok")) } },
                    text = { Text(traduz(texto)) },
                )
            }
        }
    }
}

/**
 * O andamento da figurinha: a etapa, a barra (que desliza entre uma atualização e outra) e
 * "47% · faltam cerca de 20 s", pelo mesmo cálculo das conversões.
 */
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
            }
        },
    )
}

@Composable
private fun ListaDePacotes(modelo: FigurinhasViewModel, novaFigurinha: () -> Unit, voltar: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(traduz("Figurinhas"), fontSize = 24.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = voltar) { Text(traduz("Voltar")) }
        }
        Text(
            traduz("Transforme imagens, GIFs e vídeos em figurinhas do WhatsApp, com recorte, remoção de fundo, filtros, texto e contorno. Tudo no celular, sem anúncios."),
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp,
        )
        Button(onClick = novaFigurinha, modifier = Modifier.fillMaxWidth()) { Text(traduz("Nova figurinha")) }
        if (modelo.lista.isEmpty()) {
            Text(traduz("Nenhum pacote ainda. A primeira figurinha cria o pacote."), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        }
        modelo.lista.forEach { pacote ->
            Surface(
                shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, Cores.borda),
                modifier = Modifier.fillMaxWidth().clickable { modelo.pacoteAberto = pacote },
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    MiniaturaDoPacote(modelo, pacote)
                    Column(Modifier.weight(1f)) {
                        Text(pacote.nome, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${pacote.figurinhas.size}/${Regras.MAXIMO} · ${if (pacote.animado) "animadas" else "estáticas"}" +
                                if (pacote.prontoParaWhatsApp) "" else " · faltam ${pacote.faltam}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp,
                        )
                    }
                }
            }
        }
        Dica(traduz("Pode ser uma figurinha só: quando o pacote tem menos de {0}, o app completa com cópias, que é o mínimo do WhatsApp. Até {1} por pacote, todas estáticas ou todas animadas. Depois de adicionado, o pacote atualiza no WhatsApp quando você põe ou tira figurinhas.", (Regras.MINIMO).toString(), (Regras.MAXIMO).toString()))
    }
}

@Composable
private fun MiniaturaDoPacote(modelo: FigurinhasViewModel, pacote: PacoteDeFigurinhas) {
    val bandeja = remember(pacote.id, pacote.versao) {
        pacote.figurinhas.firstOrNull()?.let { BitmapFactory.decodeFile(modelo.pacotes.arquivo(pacote, it.arquivo).absolutePath) }
    }
    Box(Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(Cores.borda), contentAlignment = Alignment.Center) {
        if (bandeja != null) Image(bandeja.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize())
        else Text("＋", fontSize = 20.sp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetalheDoPacote(
    modelo: FigurinhasViewModel,
    pacote: PacoteDeFigurinhas,
    novaFigurinha: () -> Unit,
    editar: (PacoteDeFigurinhas, Figurinha) -> Unit,
) {
    val contexto = LocalContext.current
    var renomeando by remember { mutableStateOf(false) }
    var excluindo by remember { mutableStateOf(false) }
    val adicionar = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { resultado ->
        when (resultado.resultCode) {
            Activity.RESULT_OK -> modelo.aviso = "Pacote “${pacote.nome}” no WhatsApp."
            else -> resultado.data?.getStringExtra("validation_error")?.let { erro ->
                modelo.aviso = "O WhatsApp recusou o pacote: $erro"
            }
        }
    }
    val instalados = remember { WhatsApp.instalados(contexto) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(pacote.nome, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = { modelo.pacoteAberto = null }) { Text(traduz("Pacotes")) }
        }
        Text(
            traduz("{0}/{1} figurinhas {2}", (pacote.figurinhas.size).toString(), (Regras.MAXIMO).toString(), (if (pacote.animado) "animadas" else "estáticas").toString()),
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            pacote.figurinhas.forEach { figurinha ->
                val imagem = remember(pacote.id, figurinha.arquivo) {
                    BitmapFactory.decodeFile(modelo.pacotes.arquivo(pacote, figurinha.arquivo).absolutePath)
                }
                val editavel = remember(pacote.id, pacote.versao, figurinha.arquivo) { modelo.podeEditar(pacote, figurinha) }
                Box(Modifier.size(96.dp).clip(RoundedCornerShape(8.dp)).fundoXadrez().clickable { editar(pacote, figurinha) }) {
                    if (imagem != null) Image(imagem.asImageBitmap(), contentDescription = traduz("Editar figurinha {0}", (figurinha.emojis.joinToString(" ")).toString()), modifier = Modifier.fillMaxSize())
                    if (figurinha.som != EstadoDoSom.SEM_SOM) {
                        Text("♪", color = Color.White, fontSize = 16.sp,
                            modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp).clip(CircleShape)
                                .background(Color(0x99000000)).padding(horizontal = 6.dp))
                    }
                    if (editavel) {
                        Text(
                            "✎", color = Color.White, fontSize = 13.sp,
                            modifier = Modifier.align(Alignment.BottomStart).padding(3.dp).clip(CircleShape).background(Color(0x99000000)).padding(horizontal = 6.dp),
                        )
                    }
                    Text(
                        "×", color = Color.White, fontSize = 16.sp,
                        modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).clip(CircleShape).background(Color(0x99000000))
                            .clickable { modelo.remover(pacote, figurinha) }.padding(horizontal = 7.dp),
                    )
                }
            }
            if (!pacote.cheio) {
                Box(
                    Modifier.size(96.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, Cores.borda, RoundedCornerShape(8.dp)).clickable(onClick = novaFigurinha),
                    contentAlignment = Alignment.Center,
                ) { Text("＋", fontSize = 28.sp) }
            }
        }
        if (pacote.temSom) Dica(traduz("O som vai no pacote. Use o WhatsApp 2.26.48.10 ou mais recente. Versões anteriores importam só a imagem."))
        if (instalados.isEmpty()) {
            Aviso(traduz("O WhatsApp não está instalado neste celular."))
        } else if (!pacote.prontoParaWhatsApp) {
            Text(traduz("Crie a primeira figurinha para mandar ao WhatsApp."), color = Cores.amarelo, fontSize = 13.sp)
        } else if (pacote.copiasParaOMinimo > 0) {
            Text(traduz("O WhatsApp pede {0} por pacote: o app completa com {1}.", (Regras.MINIMO).toString(), (if (pacote.copiasParaOMinimo == 1) "uma cópia" else "${pacote.copiasParaOMinimo} cópias").toString()), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        }
        val enviarUma = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { resultado ->
            if (resultado.resultCode == Activity.RESULT_OK) modelo.aviso = "Figurinha enviada ao WhatsApp."
        }
        if (pacote.figurinhas.size == 1 && !pacote.temSom) instalados.forEach { whatsapp ->
            if (remember(whatsapp) { WhatsApp.aceitaUma(contexto, whatsapp) }) OutlinedButton(
                onClick = { modelo.enviarUmaAoWhatsApp(pacote, pacote.figurinhas.first(), whatsapp) { enviarUma.launch(it) } },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(traduz("Mandar só esta figurinha ao {0}", (if (whatsapp == WhatsApp.BUSINESS) "WhatsApp Business" else "WhatsApp").toString())) }
        }
        instalados.forEach { whatsapp ->
            val jaEsta = remember(pacote.versao, whatsapp) { WhatsApp.jaAdicionado(contexto, whatsapp, pacote) }
            Button(
                onClick = { modelo.adicionarAoWhatsApp(pacote, whatsapp) { adicionar.launch(it) } },
                enabled = pacote.prontoParaWhatsApp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                val nome = if (whatsapp == WhatsApp.BUSINESS) "WhatsApp Business" else "WhatsApp"
                Text(when {
                    jaEsta && pacote.temSom -> traduz("Atualizar pacote no {0}", nome)
                    jaEsta -> "Já está no $nome (atualizado sozinho)"
                    else -> "Adicionar ao $nome"
                })
            }
        }
        if (pacote.figurinhas.isNotEmpty()) Dica(traduz("Toque numa figurinha para editar de novo."))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = novaFigurinha, enabled = !pacote.cheio) { Text(traduz("Nova figurinha")) }
            OutlinedButton(onClick = { renomeando = true }) { Text(traduz("Renomear")) }
            OutlinedButton(onClick = { excluindo = true }) { Text(traduz("Excluir")) }
        }
    }

    if (renomeando) {
        var nome by remember { mutableStateOf(pacote.nome) }
        AlertDialog(
            onDismissRequest = { renomeando = false },
            confirmButton = { TextButton(onClick = { modelo.renomear(pacote, nome); renomeando = false }) { Text(traduz("Salvar")) } },
            dismissButton = { TextButton(onClick = { renomeando = false }) { Text(traduz("Cancelar")) } },
            title = { Text(traduz("Nome do pacote")) },
            text = { OutlinedTextField(nome, { nome = it.take(Regras.NOME_MAX) }, singleLine = true) },
        )
    }
    if (excluindo) {
        AlertDialog(
            onDismissRequest = { excluindo = false },
            confirmButton = { TextButton(onClick = { modelo.excluir(pacote); excluindo = false }) { Text(traduz("Excluir")) } },
            dismissButton = { TextButton(onClick = { excluindo = false }) { Text(traduz("Cancelar")) } },
            text = { Text(traduz("Excluir o pacote “{0}” e as {1} figurinhas dele? Se ele estiver no WhatsApp, some de lá também.", (pacote.nome).toString(), (pacote.figurinhas.size).toString())) },
        )
    }
}

/** As abas do editor de figurinha; cada uma tem o ícone de mesmo nome em [AcaoEditor] (AbasDaFigurinhaTest). */
internal enum class Aba(val rotulo: String) { CAMADAS("Camadas"), ENQUADRAR("Enquadrar"), RECORTAR("Recortar"), FUNDO("Fundo"), FILTRO("Filtro"), TEXTO("Texto"), LEGENDAS("Legendas"), EFEITOS("Efeitos"), SOM("Som"), DUBLAGEM("Dublagem"), CONTORNO("Contorno"), EMOJI("Emoji") }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditorDeFigurinha(modelo: FigurinhasViewModel, abrirModelos: () -> Unit, pedirSaida: () -> Unit) {
    var catalogoAberto by remember { mutableStateOf(false) }
    if (catalogoAberto) SeletorDeStickers("figurinhas", { catalogoAberto = false }) {
        modelo.adicionarMidia(android.net.Uri.fromFile(it), descartarAoAbrir = true)
    }
    val origem = modelo.origem ?: return
    val origemSelecionada = modelo.origemSelecionada
    val edicao = modelo.edicao
    val giroVisivel = if (edicao.giro in -180..180) edicao.giro else (edicao.giro + 180).mod(360) - 180
    // No modelo: abrir outra tela (baixar um modelo de transcrição) e voltar não perde a aba.
    val aba = Aba.valueOf(modelo.abaDoEditor)
    var pincel by remember { mutableStateOf(false) }
    var apagar by remember { mutableStateOf(true) }
    var tamanhoDoPincel by remember { mutableStateOf(0.05f) }
    var salvando by remember { mutableStateOf(false) }
    // Reeditando, salvar pergunta antes: trocar a antiga ou criar outra.
    var perguntandoComoSalvar by remember { mutableStateOf(false) }
    val pedirParaSalvar = { if (modelo.editando != null) perguntandoComoSalvar = true else salvando = true }
    var importarComoFundo by remember { mutableStateOf(false) }
    val rolagemDosAjustes = rememberScrollState()
    LaunchedEffect(aba) {
        rolagemDosAjustes.scrollTo(0)
        // A prévia toca só enquanto os efeitos estão à vista; nas outras abas a figura fica parada.
        if (aba !in listOf(Aba.EFEITOS, Aba.LEGENDAS, Aba.DUBLAGEM)) modelo.pararEfeito()
    }
    // O recorte em edição (só vale ao tocar em Aplicar). Recomeça ao trocar de camada ou de aba.
    var formaDoRecorte by remember { mutableStateOf(FormaDoRecorte.QUADRADO) }
    var rascunhoDoRecorte by remember { mutableStateOf<Recorte?>(null) }
    val imagemDoRecorte = if (aba == Aba.RECORTAR) modelo.imagemParaRecorte else null
    LaunchedEffect(aba, modelo.camadaSelecionada) {
        if (aba != Aba.RECORTAR) return@LaunchedEffect
        val existente = edicao.recorte
        if (existente != null) formaDoRecorte = existente.forma
        rascunhoDoRecorte = existente ?: modelo.imagemParaRecorte?.let { recortePadrao(formaDoRecorte, it.width, it.height) }
    }
    val adicionarMidia = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) modelo.adicionarMidia(uri, importarComoFundo)
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val ladoDaPrevia = minOf(maxWidth - 16.dp, maxHeight * if (maxHeight < 440.dp) .25f else if (pincel && aba == Aba.FUNDO) .38f else .43f)
        Column(Modifier.fillMaxSize().padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (modelo.editando != null) traduz("Editar figurinha") else traduz("Nova figurinha"), style = MaterialTheme.typography.titleMedium)
            if (imagemDoRecorte != null) EditorDeRecorte(imagemDoRecorte, rascunhoDoRecorte, formaDoRecorte, { rascunhoDoRecorte = it }, Modifier.size(ladoDaPrevia))
            else PreviaEditavelDaFigurinha(modelo, aba == Aba.FUNDO && pincel, apagar, tamanhoDoPincel, Modifier.size(ladoDaPrevia))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.Center) {
                Aba.entries.forEach { opcao ->
                    AcaoDoEditor(AcaoEditor.valueOf(opcao.name), opcao.rotulo, selecionada = aba == opcao) { modelo.abaDoEditor = opcao.name }
                }
            }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rolagemDosAjustes).padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(origemSelecionada?.nome ?: modelo.camadas.firstOrNull { it.id == modelo.camadaSelecionada }?.nome ?: origem.nome,
                    style = MaterialTheme.typography.bodySmall, maxLines = 1)
                when (aba) {
                    Aba.CAMADAS -> {
                        AcaoDoEditor(AcaoEditor.EMOJI, "Stickers e GIF stickers") { catalogoAberto = true }
                        Dica(traduz("Selecione uma camada para ajustar posição, giro, filtro ou recorte sem alterar as outras."))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AcaoDoEditor(AcaoEditor.ADICIONAR, "Adicionar mídia, sticker ou GIF") { importarComoFundo = false; adicionarMidia.launch(arrayOf("image/*", "video/*")) }
                            AcaoDoEditor(AcaoEditor.TEXTO, "Adicionar texto") { modelo.adicionarTexto(); modelo.abaDoEditor = Aba.TEXTO.name }
                            AcaoDoEditor(AcaoEditor.EMOJI, "Adicionar emoji") { modelo.abaDoEditor = Aba.EMOJI.name }
                        }
                        FilterChip(selected = modelo.camadaSelecionada == null, onClick = { modelo.selecionarCamada(null) }, label = { Text(traduz("Mídia principal")) })
                        modelo.camadas.sortedByDescending { it.ordem }.forEach { camada ->
                            Column {
                                FilterChip(selected = modelo.camadaSelecionada == camada.id, onClick = { modelo.selecionarCamada(camada.id) },
                                    label = { Text("${if (!camada.visivel) "Oculta · " else ""}${camada.nome}", maxLines = 1) })
                                FlowRow {
                                    AcaoDoEditor(AcaoEditor.SUBIR, "Trazer camada para frente") { modelo.moverCamada(camada.id, 1) }
                                    AcaoDoEditor(AcaoEditor.DESCER, "Levar camada para trás") { modelo.moverCamada(camada.id, -1) }
                                    AcaoDoEditor(AcaoEditor.VISIBILIDADE, if (camada.visivel) "Ocultar camada" else "Mostrar camada", selecionada = camada.visivel) { modelo.ocultarCamada(camada.id) }
                                    AcaoDoEditor(AcaoEditor.EXCLUIR, "Excluir camada") { modelo.excluirCamada(camada.id) }
                                }
                            }
                        }
                        Rotulado("Opacidade: ${(edicao.opacidade * 100).roundToInt()}%") {
                            DeslizanteComAjusteFino(edicao.opacidade, { modelo.mudar(edicao.copy(opacidade = it)) }, passo = .01f, descricao = traduz("Opacidade"))
                        }
                        FlowRow {
                            Mescla.entries.forEach { mescla ->
                                FilterChip(selected = edicao.mescla == mescla, onClick = { modelo.mudar(edicao.copy(mescla = mescla)) }, label = { Text(traduz(mescla.rotulo)) })
                            }
                        }
                    }
                    Aba.ENQUADRAR -> {
                        Dica(traduz("Um dedo move. Dois toques e arraste no segundo inclinam frente/trás ou esquerda/direita. Pinça com dois dedos aproxima; torção gira no plano. As guias piscam quando a imagem fica no centro, encosta na borda ou se alinha com a camada de trás."))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AcaoDoEditor(AcaoEditor.ENQUADRAR, "Preencher (1×1)") { modelo.preencher() }
                            AcaoDoEditor(AcaoEditor.CONTORNO, "Caber inteira") { modelo.ajustar(edicao.copy(zoom = 1f, deslocamentoX = 0f, deslocamentoY = 0f)) }
                            AcaoDoEditor(AcaoEditor.CENTRALIZAR, "Centralizar") { modelo.ajustar(edicao.copy(deslocamentoX = 0f, deslocamentoY = 0f)) }
                        }
                        Rotulado("Zoom: ${"%.2f".format(edicao.zoom)}×") { DeslizanteComAjusteFino(edicao.zoom.coerceIn(0.3f, 6f), { modelo.ajustar(edicao.copy(zoom = it)) }, limites = 0.3f..6f, passo = .01f, descricao = traduz("Zoom")) }
                        Rotulado("Horizontal") { DeslizanteComAjusteFino(edicao.deslocamentoX, { modelo.ajustar(edicao.copy(deslocamentoX = it)) }, limites = -1f..1f, passo = .01f, descricao = traduz("Horizontal")) }
                        Rotulado("Vertical") { DeslizanteComAjusteFino(edicao.deslocamentoY, { modelo.ajustar(edicao.copy(deslocamentoY = it)) }, limites = -1f..1f, passo = .01f, descricao = traduz("Vertical")) }
                        Rotulado("Giro no plano (Z): $giroVisivel°") {
                            DeslizanteComAjusteFino(giroVisivel.toFloat(), { modelo.ajustar(edicao.copy(giro = it.roundToInt())) }, limites = -180f..180f, passo = 1f, descricao = traduz("Giro Z"))
                        }
                        Rotulado("Inclinar para frente / trás (X): ${edicao.inclinacaoX.roundToInt()}°") {
                            DeslizanteComAjusteFino(edicao.inclinacaoX, { modelo.mudar(edicao.copy(inclinacaoX = it)) }, limites = -180f..180f, passo = 1f, descricao = traduz("Inclinação X"))
                        }
                        Rotulado("Inclinar para esquerda / direita (Y): ${edicao.inclinacaoY.roundToInt()}°") {
                            DeslizanteComAjusteFino(edicao.inclinacaoY, { modelo.mudar(edicao.copy(inclinacaoY = it)) }, limites = -180f..180f, passo = 1f, descricao = traduz("Inclinação Y"))
                        }
                        Rotulado("Girar e espelhar") {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                AcaoDoEditor(AcaoEditor.GIRAR_ESQUERDA, "Girar à esquerda") { modelo.mudar(edicao.copy(giro = (edicao.giro + 90).mod(360) - 180)) }
                                AcaoDoEditor(AcaoEditor.GIRAR_DIREITA, "Girar à direita") { modelo.mudar(edicao.copy(giro = (edicao.giro + 270).mod(360) - 180)) }
                                AcaoDoEditor(AcaoEditor.ESPELHAR, "Espelhar horizontalmente", selecionada = edicao.espelharHorizontal) { modelo.mudar(edicao.copy(espelharHorizontal = !edicao.espelharHorizontal)) }
                                AcaoDoEditor(AcaoEditor.INVERTER, "De cabeça para baixo", selecionada = edicao.espelharVertical) { modelo.mudar(edicao.copy(espelharVertical = !edicao.espelharVertical)) }
                            }
                        }
                        AcaoDoEditor(AcaoEditor.REDEFINIR, "Redefinir posição e giro") { modelo.ajustar(edicao.copy(zoom = 1f, deslocamentoX = 0f, deslocamentoY = 0f, giro = 0, inclinacaoX = 0f, inclinacaoY = 0f)) }
                    }
                    Aba.RECORTAR -> {
                        if (imagemDoRecorte == null) {
                            Dica(traduz("O recorte vale para imagens e vídeos. Selecione uma mídia em Camadas; o texto se ajusta em Texto e Enquadrar."))
                        } else {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FormaDoRecorte.entries.forEach { forma ->
                                    FilterChip(selected = formaDoRecorte == forma, onClick = {
                                        formaDoRecorte = forma
                                        rascunhoDoRecorte = edicao.recorte?.takeIf { it.forma == forma }
                                            ?: recortePadrao(forma, imagemDoRecorte.width, imagemDoRecorte.height)
                                    }, label = { Text(traduz(forma.rotulo)) })
                                }
                            }
                            Dica(when (formaDoRecorte) {
                                FormaDoRecorte.LIVRE -> "Desenhe com o dedo em volta da parte que fica. Ao soltar, o traço se fecha."
                                else -> "Arraste o ${formaDoRecorte.rotulo.lowercase()} até a parte que fica e puxe a bolinha laranja para mudar o tamanho."
                            } + if (origemSelecionada?.tipo == TipoDaOrigem.VIDEO) " No vídeo, o recorte vale para todos os quadros." else "")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                // Depois de aplicar, a prévia volta a mostrar a figurinha, já com o pedaço recortado.
                                Button(onClick = { modelo.recortar(rascunhoDoRecorte); modelo.abaDoEditor = Aba.ENQUADRAR.name }, enabled = rascunhoDoRecorte?.valido == true) { Text(traduz("Aplicar recorte")) }
                                OutlinedButton(onClick = {
                                    modelo.recortar(null)
                                    rascunhoDoRecorte = recortePadrao(formaDoRecorte, imagemDoRecorte.width, imagemDoRecorte.height)
                                }, enabled = edicao.recorte != null) { Text(traduz("Tirar recorte")) }
                            }
                            if (edicao.recorte != null) Dica(traduz("Recorte aplicado: só esse pedaço vira figura. Em Enquadrar, ele se move, aproxima e gira como a mídia inteira."))
                        }
                    }
                    Aba.FUNDO -> {
                        Linha("Remover o fundo automaticamente", edicao.removerFundo) { modelo.mudar(edicao.copy(removerFundo = it)) }
                        if (modelo.animada && origemSelecionada?.tipo in listOf(TipoDaOrigem.VIDEO, TipoDaOrigem.GIF)) {
                            Dica(traduz("Na figurinha animada o fundo é removido em cada quadro ao salvar (leva um pouco mais)."))
                        } else {
                            Linha("Pincel (ajuste à mão)", pincel) { pincel = it }
                            if (pincel) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    AcaoDoEditor(AcaoEditor.APAGAR, "Apagar com o pincel", selecionada = apagar) { apagar = true }
                                    AcaoDoEditor(AcaoEditor.PINCEL, "Restaurar com o pincel", selecionada = !apagar) { apagar = false }
                                }
                                Dica(traduz("Toque e arraste para posicionar o pincel acima do dedo. Dê dois toques e arraste no segundo para apagar ou restaurar. Use caixas de zoom para trabalhar nos detalhes; dois dedos movem a área ampliada."))
                                Rotulado("Tamanho do pincel") { DeslizanteComAjusteFino(tamanhoDoPincel, { tamanhoDoPincel = it }, limites = 0.01f..0.15f, passo = .001f, descricao = traduz("Tamanho do pincel")) }
                            }
                        }
                        Text(traduz("Cor do fundo"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        SeletorDeCor(listOf(CorAndroid.TRANSPARENT) + CORES, modelo.corDeFundo) { modelo.mudarFundo(it, modelo.corFinalDoFundo) }
                        Linha("Fundo em gradiente", modelo.corFinalDoFundo != null) { modelo.mudarFundo(modelo.corDeFundo, if (it) CORES[2] else null) }
                        modelo.corFinalDoFundo?.let { cor ->
                            Text(traduz("Segunda cor"))
                            SeletorDeCor(CORES, cor) { modelo.mudarFundo(modelo.corDeFundo, it) }
                        }
                        AcaoDoEditor(AcaoEditor.FUNDO, "Usar mídia como fundo") { importarComoFundo = true; adicionarMidia.launch(arrayOf("image/*", "video/*")) }
                    }
                    Aba.FILTRO -> {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Filtro.entries.forEach { filtro ->
                                FilterChip(selected = edicao.filtro == filtro, onClick = { modelo.mudar(edicao.copy(filtro = filtro)) }, label = { Text(traduz(filtro.rotulo), fontSize = 12.sp) })
                            }
                        }
                        Rotulado("Brilho") { DeslizanteComAjusteFino(edicao.brilho, { modelo.mudar(edicao.copy(brilho = it)) }, limites = -1f..1f, passo = .01f, descricao = traduz("Brilho")) }
                        Rotulado("Contraste") { DeslizanteComAjusteFino(edicao.contraste, { modelo.mudar(edicao.copy(contraste = it)) }, limites = -0.8f..1f, passo = .01f, descricao = traduz("Contraste")) }
                        Rotulado("Saturação") { DeslizanteComAjusteFino(edicao.saturacao, { modelo.mudar(edicao.copy(saturacao = it)) }, limites = -1f..1f, passo = .01f, descricao = traduz("Saturação")) }
                    }
                    Aba.TEXTO -> if (!modelo.textoSelecionado) {
                        Dica(traduz("O texto é um objeto: depois de criado, arraste na prévia para mover; pinça aproxima, torção gira e dois toques com arraste inclinam, como nas imagens."))
                        AcaoDoEditor(AcaoEditor.TEXTO, "Adicionar texto") { modelo.adicionarTexto() }
                        val textos = modelo.camadas.filter { it.texto }
                        if (textos.isNotEmpty()) {
                            Text(traduz("Textos desta figurinha"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                textos.forEach { camada ->
                                    FilterChip(selected = false, onClick = { modelo.selecionarCamada(camada.id) },
                                        label = { Text(camada.edicao.texto.ifBlank { camada.nome }.take(20), maxLines = 1) })
                                }
                            }
                        }
                        if (modelo.temTextoAntigo) {
                            Dica(traduz("Esta figurinha tem um texto fixo, de antes desta versão. Transforme em objeto para mover, girar e inclinar."))
                            OutlinedButton(onClick = { modelo.transformarTextoEmObjeto() }) { Text(traduz("Transformar o texto em objeto")) }
                        }
                    } else {
                        if (modelo.camadaSelecionada == modelo.camadaDaLegenda?.id) Dica(traduz("Estas opções mudam a legenda inteira. O texto de cada fala fica na aba Legendas."))
                        else OutlinedTextField(edicao.texto, { modelo.mudar(edicao.copy(texto = it.take(60))) }, label = { Text(traduz("Texto")) }, modifier = Modifier.fillMaxWidth())
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Fonte.entries.forEach { fonte ->
                                FilterChip(selected = edicao.fonte == fonte, onClick = { modelo.mudar(edicao.copy(fonte = fonte)) }, label = { Text(traduz(fonte.rotulo), fontSize = 12.sp) })
                            }
                        }
                        Text(traduz("Cor do texto"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        SeletorDeCor(CORES, edicao.corDoTexto) { modelo.mudar(edicao.copy(corDoTexto = it)) }
                        Text(traduz("Contorno do texto"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        SeletorDeCor(listOf(CorAndroid.TRANSPARENT) + CORES, edicao.corDoContornoDoTexto) { modelo.mudar(edicao.copy(corDoContornoDoTexto = it)) }
                        Rotulado("Tamanho da letra") { DeslizanteComAjusteFino(edicao.tamanhoDoTexto, { modelo.mudar(edicao.copy(tamanhoDoTexto = it)) }, limites = 28f..120f, passo = 1f, descricao = traduz("Tamanho do texto")) }
                        Rotulado("Letras") {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                DisposicaoDoTexto.entries.forEach { disposicao ->
                                    FilterChip(selected = edicao.disposicaoDoTexto == disposicao, onClick = { modelo.mudar(edicao.copy(disposicaoDoTexto = disposicao)) },
                                        label = { Text(traduz(disposicao.rotulo), fontSize = 12.sp) })
                                }
                            }
                        }
                        Rotulado("Levar para") {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                PosicaoDoTexto.entries.forEach { posicao ->
                                    FilterChip(selected = false, onClick = { modelo.posicionarTexto(posicao) }, label = { Text(traduz(posicao.rotulo), fontSize = 12.sp) })
                                }
                            }
                        }
                        Dica(traduz("Arraste o texto na prévia para mover; pinça aproxima e torção gira. Zoom, giro e inclinação finos ficam em Enquadrar."))
                    }
                    Aba.LEGENDAS -> AbaDasLegendas(modelo, abrirModelos) { modelo.abaDoEditor = Aba.TEXTO.name }
                    Aba.SOM -> AbaDoSom(modelo)
                    Aba.DUBLAGEM -> AbaDaDublagem(modelo)
                    Aba.EFEITOS -> if (!modelo.podeUsarEfeitos) {
                        Dica(traduz("Efeitos precisam de figurinha animada, e esta está num pacote de estáticas: o WhatsApp não mistura os dois tipos. Crie uma figurinha nova para usar efeitos."))
                    } else {
                        Dica(if (modelo.textoSelecionado) "Para o texto entrar, sair ou se mexer sozinho. Cada camada tem os seus efeitos."
                            else "Para a mídia entrar, sair ou se mexer sozinha. Fica ainda mais divertido com o fundo removido, num rosto ou personagem. Cada camada tem os seus efeitos.")
                        // No topo: a lista de efeitos é longa, e o botão precisa estar à mão.
                        if (modelo.temEfeitos) {
                            if (!modelo.animada) Dica(traduz("Os efeitos só aparecem na figurinha animada. Escolha Animada no fim desta aba."))
                            else OutlinedButton(onClick = { if (modelo.tocandoEfeito) modelo.pararEfeito() else modelo.tocarEfeito() }) {
                                Text(if (modelo.tocandoEfeito) traduz("Parar a prévia") else traduz("Tocar na prévia"))
                            }
                        }
                        Rotulado("Entrada") {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                // A máquina de escrever só faz sentido em texto.
                                Efeitos.ENTRADAS.filter { it.first != "maquina" || modelo.textoSelecionado }.forEach { (id, nome) ->
                                    FilterChip(selected = edicao.efeitoEntrada == id, onClick = { modelo.mudarEfeito(edicao.copy(efeitoEntrada = id)) }, label = { Text(nome, fontSize = 12.sp) })
                                }
                            }
                        }
                        if (edicao.efeitoEntrada != "nenhum") Rotulado("Duração da entrada: ${"%.1f".format(edicao.duracaoEntrada)} s") {
                            DeslizanteComAjusteFino(edicao.duracaoEntrada, { modelo.mudarEfeito(edicao.copy(duracaoEntrada = it)) }, limites = .1f..10f, passo = .1f, descricao = traduz("Duração da entrada"))
                        }
                        Rotulado("Saída") {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Efeitos.SAIDAS.forEach { (id, nome) ->
                                    FilterChip(selected = edicao.efeitoSaida == id, onClick = { modelo.mudarEfeito(edicao.copy(efeitoSaida = id)) }, label = { Text(nome, fontSize = 12.sp) })
                                }
                            }
                        }
                        if (edicao.efeitoSaida != "nenhum") Rotulado("Duração da saída: ${"%.1f".format(edicao.duracaoSaida)} s") {
                            DeslizanteComAjusteFino(edicao.duracaoSaida, { modelo.mudarEfeito(edicao.copy(duracaoSaida = it)) }, limites = .1f..10f, passo = .1f, descricao = traduz("Duração da saída"))
                        }
                        Rotulado("Enquanto aparece") {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Efeitos.CONTINUOS.forEach { (id, nome) ->
                                    FilterChip(selected = edicao.efeitoContinuo == id, onClick = { modelo.mudarEfeito(edicao.copy(efeitoContinuo = id)) }, label = { Text(nome, fontSize = 12.sp) })
                                }
                            }
                        }
                        if (modelo.temEfeitos) Dica(traduz("Com efeito, a figurinha vira animada. A prévia toca no ritmo que o celular conseguir; Ver como vai ficar mostra a figurinha de verdade."))
                    }
                    Aba.CONTORNO -> {
                        Linha("Contorno de figurinha", edicao.contorno) { modelo.mudar(edicao.copy(contorno = it)) }
                        if (edicao.contorno) {
                            SeletorDeCor(CORES, edicao.corDoContorno) { modelo.mudar(edicao.copy(corDoContorno = it)) }
                            Rotulado("Largura") { DeslizanteComAjusteFino(edicao.larguraDoContorno, { modelo.mudar(edicao.copy(larguraDoContorno = it)) }, limites = 4f..24f, passo = 1f, descricao = traduz("Largura do contorno")) }
                            if (!edicao.removerFundo) Dica(traduz("Com o fundo removido, o contorno acompanha a figura; sem remover, ele contorna o quadro."))
                        }
                    }
                    Aba.EMOJI -> {
                        Dica(traduz("Toque para desenhar um emoji como camada."))
                        FlowRow {
                            EMOJIS.forEach { emoji -> TextButton(onClick = { modelo.adicionarTexto(emoji, emoji = true) }) { Text(emoji, fontSize = 24.sp) } }
                        }
                        Dica(traduz("O WhatsApp usa os emojis para sugerir a figurinha. Escolha até {0}.", (Regras.EMOJIS_MAX).toString()))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            EMOJIS.forEach { emoji ->
                                val marcado = emoji in modelo.emojis
                                FilterChip(
                                    selected = marcado,
                                    onClick = {
                                        modelo.mudarEmojis(when {
                                            marcado && modelo.emojis.size > 1 -> modelo.emojis - emoji
                                            !marcado && modelo.emojis.size < Regras.EMOJIS_MAX -> modelo.emojis + emoji
                                            else -> modelo.emojis
                                        })
                                    },
                                    label = { Text(emoji, fontSize = 18.sp) },
                                )
                            }
                        }
                    }
                }

                // Vídeo e GIF: estática (um quadro) ou animada (trecho de até 10 s).
                if (modelo.temAnimacao) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // Reeditando, o tipo segue o do pacote (o WhatsApp não mistura estática e animada).
                        FilterChip(selected = !modelo.animada, onClick = { modelo.mudarAnimada(false) }, enabled = modelo.editando == null, label = { Text(traduz("Estática (um quadro)")) })
                        FilterChip(selected = modelo.animada, onClick = { modelo.mudarAnimada(true) }, enabled = modelo.editando == null, label = { Text(traduz("Animada (até 10 s)")) })
                    }
                    if (origemSelecionada?.tipo == TipoDaOrigem.VIDEO) {
                        val opcoes = Opcoes(formato = "mp4", inicioSegundos = modelo.inicioSelecionado, fimSegundos = modelo.fimSelecionado)
                        val idDoPlayer = modelo.camadaSelecionada
                        androidx.compose.runtime.key(idDoPlayer, origemSelecionada.uri) {
                        PreviaDoTrecho(origemSelecionada.uri, video = true, opcoes = opcoes,
                            posicaoInicial = modelo.posicaoDoPlayer,
                            aoEscolherInstante = { if (modelo.origemDaCamada(idDoPlayer) === origemSelecionada) modelo.mostrarInstanteDaCamada(idDoPlayer, it) }) { novas ->
                            val ate = if (novas.fimSegundos > 0) minOf(novas.fimSegundos, novas.inicioSegundos + Regras.ANIMADA_MAX_SEGUNDOS) else novas.inicioSegundos + Regras.ANIMADA_MAX_SEGUNDOS
                            if (modelo.origemDaCamada(idDoPlayer) === origemSelecionada) modelo.mudarTrechoDaCamada(idDoPlayer, novas.inicioSegundos, ate)
                        }
                        }
                        Dica(if (!modelo.animada) "A figurinha estática usa o quadro marcado em Início."
                            else if (modelo.camadaSelecionada == null) "A figurinha animada usa o trecho entre Início e Fim (no máximo 10 s)."
                            else "O corte e a visualização valem só para esta camada. Ao terminar o trecho, o vídeo fica transparente.")
                    } else if (origemSelecionada?.tipo == TipoDaOrigem.GIF) {
                        Dica(if (modelo.animada) "O GIF vira figurinha animada (os primeiros 10 s)." else "A figurinha estática usa o primeiro quadro do GIF.")
                    }
                    if (modelo.animada) {
                        Rotulado("Quadros por segundo") {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Regras.QUADROS_POR_SEGUNDO.forEach { valor ->
                                    FilterChip(selected = modelo.quadrosPorSegundo == valor, onClick = { modelo.mudarQuadrosPorSegundo(valor) }, label = { Text("$valor") })
                                }
                            }
                        }
                        Rotulado("Repetições") {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Repeticoes.TODAS.forEach { vezes ->
                                    FilterChip(selected = modelo.repeticoes == vezes, onClick = { modelo.mudarRepeticoes(vezes) }, label = { Text(traduzNumerada(Repeticoes.rotulo(vezes)), fontSize = 12.sp) })
                                }
                            }
                        }
                        if (modelo.repeticoes != 0) Dica(traduz("A escolha fica gravada na figurinha, mas quem decide quantas vezes ela toca é o WhatsApp: ele pode repetir do jeito dele."))
                        Dica(traduz("Toda figurinha anima nessa velocidade, sem pular quadros. Se a animação tiver movimento demais para os 500 KB do WhatsApp, ela fica mais curta. Mais quadros: mais suave e mais curta."))
                        Rotulado("Duração da composição: ${"%.1f".format(modelo.duracaoDaComposicao)} s de ${"%.1f".format(modelo.duracaoDisponivel)} s disponíveis") {
                            DeslizanteComAjusteFino(modelo.duracaoDaComposicao.toFloat(),
                                modelo::mudarDuracao, limites = 0.2f..modelo.duracaoDisponivel.toFloat().coerceAtLeast(0.2f), passo = .1f, descricao = traduz("Duração"))
                        }
                        Rotulado("Prévia: ${"%.1f".format(modelo.tempoDaPrevia)} s") {
                            DeslizanteComAjusteFino(modelo.tempoDaPrevia.coerceIn(0f, modelo.duracaoDaComposicao.toFloat()),
                                modelo::mostrarInstante, limites = 0f..modelo.duracaoDaComposicao.toFloat(), passo = 1f / modelo.quadrosPorSegundo, descricao = traduz("Instante da prévia"))
                        }
                        Dica(traduz("A barra da composição avança todas as camadas juntas. O player de cada camada ajusta apenas seu próprio vídeo."))
                    }
                }

            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                AcaoDoEditor(AcaoEditor.DESFAZER, "Desfazer alteração", habilitada = modelo.podeDesfazer) { modelo.desfazer() }
                AcaoDoEditor(AcaoEditor.REFAZER, "Refazer alteração", habilitada = modelo.podeRefazer) { modelo.refazer() }
                AcaoDoEditor(AcaoEditor.TOCAR, "Ver como vai ficar", habilitada = modelo.previa != null) { modelo.verComoFica() }
                AcaoDoEditor(AcaoEditor.CANCELAR, "Cancelar edição", executar = pedirSaida)
                AcaoDoEditor(AcaoEditor.SALVAR, if (modelo.editando != null) "Salvar alterações" else "Salvar no pacote", habilitada = modelo.previa != null) { pedirParaSalvar() }
            }
        }
    }

    if (salvando) EscolherPacote(modelo) { salvando = false }
    if (modelo.exibindoPreviaFinal) PreviaFinal(modelo) {
        modelo.exibindoPreviaFinal = false
        pedirParaSalvar()
    }
    if (perguntandoComoSalvar) ComoSalvar(
        pacote = modelo.pacoteEmEdicao,
        substituir = { perguntandoComoSalvar = false; modelo.salvar(null, "") },
        nova = { perguntandoComoSalvar = false; salvando = true },
        fechar = { perguntandoComoSalvar = false },
    )
}

/**
 * As guias por cima da prévia: a cruz do centro, fraca, enquanto o dedo mexe; e, piscando, cada
 * linha em que a imagem encaixou (centro, borda, outra camada). Vibra de leve ao encaixar.
 */
@Composable
internal fun GuiasDoEnquadramento(modelo: FigurinhasViewModel) {
    if (!modelo.mostrandoGuias) return
    val vibrar = LocalHapticFeedback.current
    val quantas = modelo.guias.size + if (modelo.giroReto) 1 else 0
    LaunchedEffect(quantas) { if (quantas > 0) vibrar.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    val pisca by rememberInfiniteTransition(label = traduz("guias")).animateFloat(
        initialValue = 1f, targetValue = 0.35f,
        animationSpec = infiniteRepeatable(tween(260), RepeatMode.Reverse), label = traduz("pisca"),
    )
    val guias = modelo.guias
    Canvas(Modifier.fillMaxSize()) {
        val fraca = Color.White.copy(alpha = 0.22f)
        drawLine(fraca, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), strokeWidth = 1.dp.toPx())
        drawLine(fraca, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = 1.dp.toPx())
        guias.forEach { guia ->
            val cor = when (guia.tipo) {
                Guias.Tipo.CENTRO -> Cores.laranja
                Guias.Tipo.BORDA -> Color(0xFF4FC3F7)
                Guias.Tipo.CAMADA -> Color(0xFFE040FB)
            }.copy(alpha = pisca)
            // A borda fica colada no canto arredondado: mais grossa para aparecer.
            val largura = (if (guia.tipo == Guias.Tipo.BORDA) 5.dp else 2.dp).toPx()
            if (guia.vertical) {
                val x = (guia.posicao * size.width).coerceIn(largura / 2, size.width - largura / 2)
                drawLine(cor, Offset(x, 0f), Offset(x, size.height), strokeWidth = largura)
            } else {
                val y = (guia.posicao * size.height).coerceIn(largura / 2, size.height - largura / 2)
                drawLine(cor, Offset(0f, y), Offset(size.width, y), strokeWidth = largura)
            }
        }
    }
    if (modelo.giroReto) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Text(
                traduz("Reta ✓"), color = Color.White.copy(alpha = pisca), fontSize = 12.sp,
                modifier = Modifier.padding(6.dp).clip(RoundedCornerShape(10.dp)).background(Color(0x99000000)).padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
}

/**
 * A figurinha de verdade, gerada pelo mesmo caminho do Salvar, tocando em loop: o que se vê aqui
 * é exatamente o que vai para o pacote (duração, quadros por segundo, enquadramento, tamanho).
 */
@Composable
private fun PreviaFinal(modelo: FigurinhasViewModel, salvar: () -> Unit) {
    val previa = modelo.previaFinal ?: return
    // Cada "Ver de novo" recomeça a animação e o som juntos, como no WhatsApp.
    var rodada by remember(previa) { mutableIntStateOf(0) }
    var tocando by remember(previa) { mutableStateOf<android.media.MediaPlayer?>(null) }
    DisposableEffect(previa) {
        val tocador = previa.som?.let { som ->
            runCatching {
                android.media.MediaPlayer().apply {
                    setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    setDataSource(som.absolutePath)
                    // Com o áudio do vídeo, o som tem exatamente um ciclo e volta junto com o primeiro quadro.
                    isLooping = previa.somEmLaco
                    prepare()
                }
            }.getOrNull()
        }
        tocando = tocador
        onDispose { tocador?.runCatching { stop(); release() }; tocando = null }
    }
    AlertDialog(
        onDismissRequest = { modelo.exibindoPreviaFinal = false },
        title = { Text(traduz("Assim vai ficar")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp)).fundoXadrez()
                    .semantics { contentDescription = traduz(if (previa.som != null) "Prévia da figurinha com som" else "Prévia da figurinha") }) {
                    key(rodada) {
                        AndroidView(
                            factory = { contexto -> android.widget.ImageView(contexto).apply { scaleType = android.widget.ImageView.ScaleType.FIT_CENTER } },
                            update = { vista ->
                                val desenho = android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(previa.arquivo))
                                vista.setImageDrawable(desenho)
                                val animada = desenho as? android.graphics.drawable.AnimatedImageDrawable
                                val tocador = tocando
                                if (animada != null && tocador != null) {
                                    // Quando a figurinha para (repetições contadas), o som para junto.
                                    animada.registerAnimationCallback(object : android.graphics.drawable.Animatable2.AnimationCallback() {
                                        override fun onAnimationEnd(drawable: android.graphics.drawable.Drawable?) {
                                            if (previa.somEmLaco) tocador.runCatching { pause() }
                                        }
                                    })
                                }
                                tocador?.runCatching { seekTo(0); start() }
                                // Sem forçar a repetição: a prévia toca as vezes que a figurinha tem gravadas.
                                animada?.start()
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                val kb = (previa.bytes + 1023) / 1024
                Text(
                    if (previa.animada) "${"%.1f".format(previa.segundos)} s · ${previa.quadrosPorSegundo} quadros/s · $kb KB de ${Regras.ANIMADA_MAX_BYTES / 1024} KB"
                    else "Estática · $kb KB de ${Regras.ESTATICA_MAX_BYTES / 1024} KB",
                    fontSize = 13.sp,
                )
                if (previa.som != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(traduz("Com som, como vai tocar no WhatsApp."), fontSize = 12.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { rodada++ }) { Text(traduz("Ver de novo")) }
                    }
                }
                if (previa.encurtada) {
                    Text(
                        "A animação tem movimento demais para os 500 KB do WhatsApp: para manter ${previa.quadrosPorSegundo} quadros/s, ela ficou com " +
                            "${"%.1f".format(previa.segundos)} s. Com menos quadros por segundo ou menos movimento, ela fica mais longa.",
                        fontSize = 12.sp, color = Cores.amarelo,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = salvar) { Text(traduz(if (modelo.editando != null) "Salvar alterações" else "Salvar no pacote")) } },
        dismissButton = { TextButton(onClick = { modelo.exibindoPreviaFinal = false }) { Text(traduz("Ajustar mais")) } },
    )
}

/** Ao salvar uma figurinha reaberta: trocar a que está no pacote ou guardar outra, sem mexer na antiga. */
@Composable
private fun ComoSalvar(pacote: PacoteDeFigurinhas?, substituir: () -> Unit, nova: () -> Unit, fechar: () -> Unit) {
    AlertDialog(
        onDismissRequest = fechar,
        title = { Text(traduz("Como quer salvar?")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OpcaoDeSalvar("Salvar como nova figurinha", traduz("A antiga continua como está."), nova)
                OpcaoDeSalvar("Salvar em cima da antiga",
                    if (pacote != null) traduz("Troca a figurinha em “{0}”. A versão antiga não volta.", pacote.nome)
                    else traduz("Troca a figurinha no pacote. A versão antiga não volta."), substituir)
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = fechar) { Text(traduz("Cancelar")) } },
    )
}

@Composable
private fun OpcaoDeSalvar(titulo: String, detalhe: String, escolher: () -> Unit) {
    OutlinedButton(onClick = escolher, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Text(traduz(titulo))
            Text(detalhe, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Para qual pacote vai a figurinha: um que já existe (do mesmo tipo e com espaço) ou um novo. */
@Composable
private fun EscolherPacote(modelo: FigurinhasViewModel, fechar: () -> Unit) {
    val compativeis = remember { modelo.pacotesCompativeis() }
    // Reeditando, a nova começa no mesmo pacote da antiga (se ainda couber).
    val atual = remember { modelo.pacoteEmEdicao }
    var escolhido by remember { mutableStateOf(compativeis.firstOrNull { it.id == atual?.id } ?: compativeis.firstOrNull()) }
    var nome by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = fechar,
        title = { Text(traduz(if (atual != null) "Salvar como nova figurinha" else "Salvar no pacote")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (atual?.cheio == true) Dica(traduz("“{0}” já tem {1} figurinhas, o máximo do WhatsApp. Escolha outro pacote.", atual.nome, Regras.MAXIMO.toString()))
                compativeis.forEach { pacote ->
                    Row(Modifier.fillMaxWidth().clickable { escolhido = pacote }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = escolhido?.id == pacote.id, onClick = { escolhido = pacote })
                        Text("${pacote.nome} (${pacote.figurinhas.size}/${Regras.MAXIMO})")
                    }
                }
                Row(Modifier.fillMaxWidth().clickable { escolhido = null }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = escolhido == null, onClick = { escolhido = null })
                    Text(traduz("Novo pacote"))
                }
                if (escolhido == null) {
                    OutlinedTextField(nome, { nome = it.take(Regras.NOME_MAX) }, label = { Text(traduz("Nome do pacote")) }, singleLine = true)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { modelo.salvar(escolhido, nome, comoNova = atual != null); fechar() }, enabled = escolhido != null || nome.isNotBlank()) { Text(traduz("Salvar")) }
        },
        dismissButton = { TextButton(onClick = fechar) { Text(traduz("Cancelar")) } },
    )
}

@Composable
private fun Rotulado(rotulo: String, conteudo: @Composable () -> Unit) {
    Column {
        Text(traduz(rotulo), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        conteudo()
    }
}

@Composable
private fun Linha(rotulo: String, ligado: Boolean, mudar: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(traduz(rotulo), fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(checked = ligado, onCheckedChange = mudar, modifier = Modifier.semantics { contentDescription = traduz(rotulo) })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SeletorDeCor(cores: List<Int>, atual: Int, escolher: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        cores.forEach { cor ->
            Box(
                Modifier.size(32.dp).clip(CircleShape)
                    .then(if (cor == CorAndroid.TRANSPARENT) Modifier.fundoXadrez() else Modifier.background(Color(cor)))
                    .border(if (cor == atual) 3.dp else 1.dp, if (cor == atual) Cores.laranja else Cores.borda, CircleShape)
                    .clickable { escolher(cor) },
            )
        }
    }
}

/** O xadrez cinza que mostra onde a figurinha é transparente. */
private fun Modifier.fundoXadrez(): Modifier = this.background(Color(0xFF2A2A33)).drawBehind {
    val quadrado = 12.dp.toPx()
    var y = 0f
    var linha = 0
    while (y < size.height) {
        var x = if (linha % 2 == 0) 0f else quadrado
        while (x < size.width) {
            drawRect(Color(0xFF3A3A44), Offset(x, y), Size(quadrado, quadrado))
            x += quadrado * 2
        }
        y += quadrado
        linha++
    }
}

/**
 * O som da figurinha: galeria, som livre sorteado do catálogo e gravação na hora, com
 * edição rápida e prévia do trecho que acompanha o pacote.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AbaDoSom(modelo: FigurinhasViewModel) {
    val contexto = LocalContext.current
    val galeria = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> uri?.let(modelo::somDaGaleria) }
    val microfone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) modelo.alternarGravacaoDoSom() else modelo.aviso = "Sem a permissão do microfone não dá para gravar o som."
    }
    Dica(traduz("Escolha ou grave até 10 s de áudio. Adicione o pacote ao WhatsApp e toque na figurinha na conversa para ouvir."))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (modelo.temVideoParaOSom) Button(onClick = modelo::usarAudioDoVideo,
            enabled = modelo.trabalhandoNoSom == null && !modelo.gravandoSom) { Text(traduz("Usar o áudio do vídeo")) }
        OutlinedButton(onClick = { galeria.launch("audio/*") }, enabled = modelo.trabalhandoNoSom == null && !modelo.gravandoSom) { Text(traduz("Da galeria")) }
        OutlinedButton(onClick = modelo::somAleatorio, enabled = modelo.trabalhandoNoSom == null && !modelo.gravandoSom) { Text(traduz("Som aleatório livre")) }
        Button(onClick = {
            if (modelo.gravandoSom || contexto.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) modelo.alternarGravacaoDoSom()
            else microfone.launch(android.Manifest.permission.RECORD_AUDIO)
        }, enabled = modelo.trabalhandoNoSom == null) { Text(if (modelo.gravandoSom) traduz("Parar a gravação") else traduz("Gravar agora")) }
    }
    modelo.trabalhandoNoSom?.let { Text(traduzNumerada(it), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp) }
    if (modelo.gravandoSom) Text(traduz("Gravando… até {0} s.", (SomDaFigurinha.DURACAO_MAX.toInt()).toString()), color = Cores.amarelo, fontSize = 13.sp)
    val som = modelo.som ?: return
    val total = modelo.brutoDoSom?.segundos ?: som.duracao
    if (som.dublado) OpcoesDoSomDublado(modelo)
    if (som.doVideo) {
        Text(traduz(if (som.dublado) "Dublagem do vídeo" else "Áudio do vídeo") + (modelo.nomeDaCamadaDoSom()?.let { " · $it" } ?: ""), fontWeight = FontWeight.SemiBold)
        Text(traduz("O som acompanha o corte da camada de vídeo e recomeça junto com a animação a cada repetição."),
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    } else Text(
        "${when (som.origem) { SomDaFigurinha.Origem.GALERIA -> "Da galeria"; SomDaFigurinha.Origem.CATALOGO_LIVRE -> "Som livre"
            SomDaFigurinha.Origem.GRAVACAO -> "Gravado agora"; SomDaFigurinha.Origem.VIDEO -> "Áudio do vídeo"; SomDaFigurinha.Origem.DUBLAGEM -> "Dublagem" }} · " +
            "trecho de ${"%.1f".format(som.duracao)} s de ${"%.1f".format(total)} s",
        fontWeight = FontWeight.SemiBold,
    )
    som.credito?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = modelo::ouvirSom, enabled = modelo.trabalhandoNoSom == null) { Text(traduz("Ouvir")) }
        OutlinedButton(onClick = modelo::removerSom) { Text(traduz("Tirar o som")) }
    }
    if (!som.doVideo) Rotulado("Começo do trecho: ${"%.1f".format(som.inicio)} s") {
        Slider(value = som.inicio.toFloat(), onValueChange = { v -> modelo.mudarSom { it.copy(inicio = v.toDouble()) } },
            valueRange = 0f..(total - 0.1).coerceAtLeast(0.1).toFloat())
    }
    if (!som.doVideo) Rotulado("Duração: ${"%.1f".format(som.duracao)} s (até ${SomDaFigurinha.DURACAO_MAX.toInt()} s)") {
        Slider(value = som.duracao.toFloat(), onValueChange = { v -> modelo.mudarSom { it.copy(duracao = v.toDouble()) } },
            valueRange = 0.1f..SomDaFigurinha.DURACAO_MAX.toFloat())
    }
    Rotulado("Efeitos prontos") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PresetDoSom.entries.forEach { preset ->
                FilterChip(som.efeitos == preset.efeitos, { modelo.mudarSom { it.copy(efeitos = preset.efeitos) } }, { Text(traduz(preset.rotulo)) })
            }
        }
    }
    val e = som.efeitos
    fun mudar(novo: EfeitosDoSom) = modelo.mudarSom { it.copy(efeitos = novo) }
    Rotulado("Tom: ${if (e.tom >= 0) "+" else ""}${e.tom.toInt()} semitons") {
        Slider(value = e.tom.toFloat(), onValueChange = { mudar(e.copy(tom = Math.round(it).toDouble())) }, valueRange = -12f..12f, steps = 23)
    }
    Rotulado("Velocidade: ${"%.2f".format(e.velocidade)}×") {
        Slider(value = e.velocidade.toFloat(), onValueChange = { mudar(e.copy(velocidade = it.toDouble())) }, valueRange = 0.5f..2f)
    }
    Rotulado("Timbre") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Timbre.entries.forEach { t -> FilterChip(e.timbre == t, { mudar(e.copy(timbre = t)) }, { Text(traduz(t.rotulo)) }) }
        }
    }
    Rotulado("Reverb: ${(e.reverb * 100).toInt()}%") { Slider(value = e.reverb.toFloat(), onValueChange = { mudar(e.copy(reverb = it.toDouble())) }) }
    Rotulado("Eco: ${(e.eco * 100).toInt()}%") { Slider(value = e.eco.toFloat(), onValueChange = { mudar(e.copy(eco = it.toDouble())) }) }
    Rotulado("Tremolo: ${(e.tremolo * 100).toInt()}%") { Slider(value = e.tremolo.toFloat(), onValueChange = { mudar(e.copy(tremolo = it.toDouble())) }) }
    Rotulado("Volume: ${(e.volume * 100).toInt()}%") { Slider(value = e.volume.toFloat(), onValueChange = { mudar(e.copy(volume = it.toDouble())) }, valueRange = 0f..2f) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(e.reduzirRuido, { mudar(e.copy(reduzirRuido = it)) }); Text(traduz("Reduzir ruído"))
        Spacer(Modifier.width(12.dp))
        Checkbox(e.robotico, { mudar(e.copy(robotico = it)) }); Text(traduz("Robótico"))
    }
}
