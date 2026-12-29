package br.com.smellsliketech.converter.player

import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.relocation.BringIntoViewRequester
import android.media.MediaPlayer
import br.com.smellsliketech.converter.documento.EditorDeDocumentoActivity
import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.IBinder
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import android.util.Rational
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.activity.ComponentActivity
import br.com.smellsliketech.converter.traduz
import com.awxkee.jxlcoder.JxlCoder
import com.awxkee.jxlcoder.PreferredColorConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class Fonte(val uri: Uri, val nome: String, val formato: Int)

internal fun InputStream.readBounded(limit: Int): ByteArray {
    val buffer = ByteArray(minOf(16384, limit))
    val output = ByteArrayOutputStream()
    while (output.size() < limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit - output.size()))
        if (count <= 0) break
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

private fun identificar(context: Context, uri: Uri): Fonte {
    require(uri.scheme == "content")
    val resolver = context.contentResolver
    val nome = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0)?.take(512) else null
    } ?: "Arquivo local"
    val bytes = requireNotNull(resolver.openInputStream(uri)).use { it.readBounded(PlayerNative.probeLimit + 1) }
    val completa = bytes.size <= PlayerNative.probeLimit
    val formato = if (bytes.isEmpty()) 0 else PlayerNative.probe(if (completa) bytes else bytes.copyOf(PlayerNative.probeLimit), completa)
    return Fonte(uri, nome, formato)
}

@Composable
internal fun TelaPlayer(uri: Uri?, selecionar: (Uri?) -> Unit, voltar: () -> Unit, converter: (Uri, IntervaloDoPlayer?) -> Unit,
    dublar: (Uri) -> Unit = { converter(it, null) }, encaminhar: (EnvioDoPlayer) -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current as? ComponentActivity
    val armazenamentoSessao = remember(context) { ArmazenamentoDeSessaoDoPlayer(File(context.filesDir, "player")) }
    val cloudStore = remember(context) { br.com.smellsliketech.converter.cloudsync.AndroidCloudSyncStore(context.applicationContext) }
    var estadoLocal by remember { mutableStateOf(armazenamentoSessao.carregar()) }
    val recentesArquivo = remember(context) { RecentesDoPlayer.de(context) }
    var recentes by remember { mutableStateOf(recentesArquivo.listar()) }
    var intervaloAB by remember { mutableStateOf(estadoLocal.session.selection) }
    var trilhaAudio by remember { mutableStateOf(estadoLocal.session.tracks["audio"]) }
    var avisoBackup by remember { mutableStateOf<String?>(null) }
    var posicaoParaRestaurarUs by remember { mutableStateOf<Long?>(null) }
    var fonte by remember(uri) { mutableStateOf<Fonte?>(null) }
    var erro by remember(uri) { mutableStateOf<String?>(null) }
    // Abas: cada arquivo aberto guarda as próprias alterações de texto até ser salvo ou fechado.
    val abas = remember { mutableStateListOf<AbaDoPlayer>() }
    val pendentes = remember { mutableStateMapOf<Uri, EdicaoPendente>() }
    var saidaPendente by remember(uri) { mutableStateOf<(() -> Unit)?>(null) }
    fun sairComCuidado(acao: () -> Unit) {
        if (pendentes.isNotEmpty()) saidaPendente = acao else acao()
    }
    // Todo arquivo abre em tela cheia; sair dela mostra o visor fixo em cima e os ajustes embaixo.
    var telaCheiaPedida by remember { mutableStateOf(true) }
    var controlesVisiveis by remember(uri) { mutableStateOf(true) }
    var toquesNosControles by remember { mutableIntStateOf(0) }
    // Com um menu da barra aberto, os controles não somem debaixo dele.
    var menuDaBarra by remember(uri) { mutableStateOf(false) }
    var emPip by remember(activity) { mutableStateOf(activity?.isInPictureInPictureMode == true) }
    DisposableEffect(activity) {
        activity?.let { ServicoDoPlayer.telaDoPlayer = it.javaClass }
        onDispose { }
    }
    var tema by remember { mutableStateOf(TemasDoPlayer.carregar(context)) }
    val energia = lembrarEstadoDeEnergia()
    val servico = lembrarServicoDoPlayer(((fonte?.formato ?: 0) shr 8) in 1..2)
    val metricasLocais = remember { MetricasDoPlayer() }
    val metricas = servico?.metricas ?: metricasLocais

    fun salvarSessaoLocal(atualizarNuvem: Boolean = true) {
        val trilhasAtuais = buildMap { trilhaAudio?.let { put("audio", it) } }
        val uris = abas.map { it.uri.toString() }
        val fila = abas.map { DescritorDeFila(ArmazenamentoDeSessaoDoPlayer.sanitizarRotulo(it.nome), ArmazenamentoDeSessaoDoPlayer.inferirTipoMidia(it.nome)) }
        val indiceAtivo = abas.indexOfFirst { it.uri == uri }.coerceAtLeast(0)
        val posUs = (servico?.estado?.value?.posicao?.toLong() ?: 0L) * 1000L
        estadoLocal = armazenamentoSessao.salvar(
            estadoLocal.copy(
                session = SnapshotDeSessao(
                    localUris = uris,
                    queue = fila,
                    activeIndex = indiceAtivo,
                    positionUs = posUs,
                    tracks = trilhasAtuais,
                    selection = intervaloAB,
                    updatedAtMs = System.currentTimeMillis(),
                ),
            ),
        )
        if (atualizarNuvem && estadoLocal.cloudBackupEnabled) {
            runCatching { cloudStore.sincronizarBackupDoPlayer(estadoLocal) }
        }
    }

    LaunchedEffect(Unit) {
        val retorno = CoordenadorDeHandoff.consumir("player")
        val pausada = CoordenadorDeHandoff.retomarSessao()
        // A sessão pausada só volta quando o Player retorna de um estúdio com o arquivo aberto.
        // Aberto pela tela inicial, ele começa vazio: nunca fica preso ao último arquivo.
        if (pausada != null && uri != null) {
            // A fila depende do formato real. Uma permissão vencida não deve impedir o retorno.
            for (u in pausada.filaUris.distinct().take(200)) {
                if (u == uri || u == retorno?.uri || abas.any { it.uri == u }) continue
                val item = withContext(Dispatchers.IO) { runCatching { identificar(context, u) }.getOrNull() }
                if (item != null && abas.none { it.uri == u }) abas.add(AbaDoPlayer(u, item.nome, item.formato))
            }
            if (retorno == null && uri == pausada.ativa) {
                trilhaAudio = pausada.trilhas["audio"]
                intervaloAB = pausada.intervalo
                if (pausada.posicaoUs > 0L) posicaoParaRestaurarUs = pausada.posicaoUs
            }
        }
        if (retorno != null) {
            intervaloAB = null
            trilhaAudio = null
            if (uri != retorno.uri) selecionar(retorno.uri)
        }
    }

    LaunchedEffect(servico?.estado?.collectAsState()?.value?.pronto) {
        val srv = servico ?: return@LaunchedEffect
        val estadoSrv = srv.estado.value
        if (estadoSrv.pronto && estadoSrv.uri == uri) {
            posicaoParaRestaurarUs?.let { posUs ->
                posicaoParaRestaurarUs = null
                val posMs = posUs / 1000L
                if (posMs in 1L until estadoSrv.duracao.toLong()) srv.buscar(posMs)
            }
            trilhaAudio?.let { srv.selecionarTrilhaDeAudio(it) }
        }
    }
    DisposableEffect(activity) {
        val listener = Consumer<PictureInPictureModeChangedInfo> { emPip = it.isInPictureInPictureMode }
        activity?.addOnPictureInPictureModeChangedListener(listener)
        onDispose { activity?.removeOnPictureInPictureModeChangedListener(listener) }
    }
    val entrarEmPip: ((Float) -> Unit)? = if (activity != null &&
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) { ratio ->
        val aspect = Rational((ratio.coerceIn(.42f, 2.39f) * 1000).toInt(), 1000)
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(aspect)
            .setActions(servico?.acoesDePip().orEmpty())
            .build()
        runCatching { activity.enterPictureInPictureMode(params) }
    } else null
    val sair = { sairComCuidado { servico?.fechar(); voltar() } }
    val abrir = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { novo ->
        if (novo?.scheme == "content" && novo != uri) { servico?.fechar(); selecionar(novo) }
    }
    var repetirFila by remember { mutableStateOf(false) }
    var filaAleatoria by remember { mutableStateOf(false) }
    var continuarEm by remember { mutableStateOf<Uri?>(null) }
    val estadoDaFila by (servico?.estado ?: vazioDoPlayer).collectAsState()
    val telaCheia = telaCheiaPedida && fonte != null && !emPip
    // No vídeo tocando em tela cheia, os controles somem sozinhos; um toque os traz de volta.
    val videoTocando = telaCheia && (fonte?.formato?.shr(8) == 2) && estadoDaFila.tocando && !estadoDaFila.soAudio
    LaunchedEffect(controlesVisiveis, toquesNosControles, videoTocando, menuDaBarra) {
        if (!videoTocando) { controlesVisiveis = true; return@LaunchedEffect }
        if (controlesVisiveis && !menuDaBarra) {
            delay(4000)
            controlesVisiveis = false
        }
    }
    DisposableEffect(activity, telaCheia) {
        val janela = activity?.window
        if (!telaCheia || janela == null) return@DisposableEffect onDispose { }
        val view = janela.decorView
        val controller = WindowCompat.getInsetsController(janela, view)
        val comportamento = controller.systemBarsBehavior
        val status = WindowInsetsCompat.Type.statusBars()
        val nav = WindowInsetsCompat.Type.navigationBars()
        val insets = ViewCompat.getRootWindowInsets(view)
        val visiveis = (if (insets?.isVisible(status) != false) status else 0) or (if (insets?.isVisible(nav) != false) nav else 0)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(status or nav)
        onDispose {
            controller.systemBarsBehavior = comportamento
            if (visiveis != 0) controller.show(visiveis)
        }
    }
    LaunchedEffect(estadoDaFila.terminou, estadoDaFila.uri) {
        val atual = estadoDaFila.uri ?: return@LaunchedEffect
        if (!estadoDaFila.terminou || atual != uri) return@LaunchedEffect
        val midias = abas.filter { it.formato shr 8 in 1..2 }
        val indice = midias.indexOfFirst { it.uri == atual }
        val proxima = midias.getOrNull(proximoNaFila(indice, midias.size, repetirFila, filaAleatoria)) ?: return@LaunchedEffect
        if (proxima.uri == atual) {
            servico?.buscar(0)
            servico?.reproduzir()
        } else {
            continuarEm = proxima.uri
            servico?.fechar()
            selecionar(proxima.uri)
        }
    }
    LaunchedEffect(estadoDaFila.pronto, estadoDaFila.uri) {
        if (estadoDaFila.pronto && continuarEm != null && continuarEm == estadoDaFila.uri) {
            continuarEm = null
            servico?.reproduzir()
        }
    }
    var fechandoAba by remember { mutableStateOf<AbaDoPlayer?>(null) }
    fun fecharAba(aba: AbaDoPlayer) {
        val posicao = abas.indexOf(aba)
        abas.remove(aba)
        pendentes.remove(aba.uri)
        if (aba.uri == uri) {
            servico?.fechar()
            selecionar(abas.getOrNull(posicao.coerceAtMost(abas.lastIndex))?.uri)
        }
    }
    fechandoAba?.let { aba ->
        AlertDialog(onDismissRequest = { fechandoAba = null },
            title = { Text(traduz("Fechar aba")) },
            text = { Text("${aba.nome}\n${traduz("Descartar as alterações de texto sem salvar uma cópia?")}") },
            confirmButton = { TextButton(onClick = { fechandoAba = null; fecharAba(aba) }) { Text(traduz("Descartar alterações")) } },
            dismissButton = { TextButton(onClick = { fechandoAba = null }) { Text(traduz("Continuar editando")) } })
    }
    BackHandler { if (telaCheia) telaCheiaPedida = false else sair() }
    saidaPendente?.let { acao ->
        AlertDialog(onDismissRequest = { saidaPendente = null },
            title = { Text(traduz("Alterações no texto")) },
            text = { Text(traduz("Descartar as alterações de texto sem salvar uma cópia?")) },
            confirmButton = { TextButton(onClick = { saidaPendente = null; acao() }) { Text(traduz("Descartar alterações")) } },
            dismissButton = { TextButton(onClick = { saidaPendente = null }) { Text(traduz("Continuar editando")) } })
    }
    LaunchedEffect(uri) {
        if (uri == null) return@LaunchedEffect
        metricasLocais.iniciarAbertura()
        try {
            val identificada = withContext(Dispatchers.IO) { identificar(context, uri) }
            // Entra na lista antes de aparecer, e sem cancelar: quem volta logo em seguida também a encontra lá.
            recentes = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                RecentesDoPlayer.guardarPermissao(context, uri)
                recentesArquivo.registrar(uri, identificada.nome, identificada.formato)
            }
            fonte = identificada
            metricasLocais.concluirAbertura()
            metricasLocais.atualizar(0, 0, Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory())
            if (abas.none { it.uri == uri }) {
                // Arquivo novo abre em tela cheia; trocar de aba mantém o modo escolhido.
                telaCheiaPedida = true
                abas.add(AbaDoPlayer(uri, identificada.nome, identificada.formato))
                // Até oito abas; a mais antiga sem alterações dá lugar à nova.
                if (abas.size > 8) abas.firstOrNull { it.uri != uri && it.uri !in pendentes }?.let { abas.remove(it) }
            }
        }
        catch (cancelado: CancellationException) { throw cancelado }
        catch (_: Exception) { erro = "Não foi possível abrir o arquivo. Ele pode ter sido movido ou apagado." }
        catch (_: LinkageError) { erro = "O núcleo do SLT Player não está disponível." }
    }
    val ativo = fonte
    val espacamento = 10.dp
    TemaDoPlayer(tema) { paleta ->
    val cabecalho: @Composable ColumnScope.() -> Unit = {
        // Quebra em linhas em vez de rolar: todos os botões do cabeçalho ficam à vista.
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BotaoDeIcone(IconeDoPlayer.VOLTAR, traduz("Voltar"), claro = false, aoTocar = sair)
            Text("SLT Player", style = MaterialTheme.typography.titleLarge, modifier = Modifier.align(Alignment.CenterVertically))
            Button(onClick = { abrir.launch(arrayOf("*/*")) }, modifier = Modifier.heightIn(min = 44.dp)) { Text(traduz("Abrir arquivo")) }
            // Música e vídeo têm a tela cheia ao lado da barra de busca; imagem e documento, aqui.
            if (ativo != null && ativo.formato shr 8 !in 1..2) BotaoDeIcone(IconeDoPlayer.TELA_CHEIA, traduz("Tela cheia"), claro = false) {
                telaCheiaPedida = true; controlesVisiveis = true
            }
            if (ativo != null && ativo.formato shr 8 == 2 && entrarEmPip != null) BotaoDeIcone(IconeDoPlayer.JANELA_FLUTUANTE,
                traduz("Janela flutuante"), claro = false) { entrarEmPip(servico?.estado?.value?.proporcao ?: (16f / 9)) }
            if (ativo != null) AcoesDaMidia(ativo) { erro = it }
            BotaoTornarPadrao()
        }
        energia.aviso?.let { aviso ->
            Text(traduz(aviso), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        erro?.let { Text(traduz(it), color = MaterialTheme.colorScheme.error) }
        if (ativo == null && uri != null && erro == null) Text(traduz("Identificando arquivo…"))
        if (abas.size > 1 || pendentes.isNotEmpty()) Row(
            Modifier.horizontalScroll(rememberScrollState()).semantics { contentDescription = traduz("Abas abertas") },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (aba in abas) {
                val marcada = aba.uri == uri
                val rotulo = (if (aba.uri in pendentes) "● " else "") + aba.nome
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (marcada) Button(onClick = {}, modifier = Modifier.semantics { selected = true }) { Text(rotulo, maxLines = 1) }
                    else OutlinedButton(onClick = { servico?.fechar(); selecionar(aba.uri) }) { Text(rotulo, maxLines = 1) }
                    TextButton(onClick = { if (aba.uri in pendentes) fechandoAba = aba else fecharAba(aba) },
                        modifier = Modifier.semantics { contentDescription = "${traduz("Fechar aba")} ${aba.nome}" }) { Text("×") }
                }
            }
        } else if (ativo != null) Text(ativo.nome, style = MaterialTheme.typography.titleSmall, maxLines = 1)
    }
    val painelDoTema: @Composable () -> Unit = {
        PainelDeTemaDoPlayer(
            config = tema,
            paleta = paleta,
            aoAlterar = { tema = TemasDoPlayer.salvar(context, it) },
            aoRestaurar = { tema = TemasDoPlayer.restaurar(context) },
        )
    }
    if (ativo == null) {
        // Sem arquivo aberto: o Player começa vazio e oferece só a lista dos abertos há pouco.
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(paleta.espacamentoDp.dp)) {
            cabecalho()
            ListaDeRecentes(
                recentes = recentes,
                abrir = { item -> servico?.fechar(); erro = null; selecionar(item.uri) },
                remover = { item ->
                    RecentesDoPlayer.soltarPermissao(context, item.uri)
                    recentes = recentesArquivo.remover(item.uri)
                },
                limpar = {
                    for (item in recentes) RecentesDoPlayer.soltarPermissao(context, item.uri)
                    recentesArquivo.limpar()
                    recentes = emptyList()
                },
            )
            PainelTecnicoDoPlayer(metricas) { remoto -> servico?.fechar(); selecionar(remoto) }
            painelDoTema()
        }
        return@TemaDoPlayer
    }
    val tipo = ativo.formato shr 8
    fun enviar(destino: DestinoDoPlayer) = sairComCuidado {
        val posUs = (servico?.estado?.value?.posicao?.toLong() ?: 0L) * 1000L
        val trilhasAtuais = buildMap { trilhaAudio?.let { put("audio", it) } }
        val alvoContrato = when (destino) {
            DestinoDoPlayer.VIDEO -> "video-studio"
            DestinoDoPlayer.IMAGEM -> "image-editor"
            DestinoDoPlayer.MUSICA -> "music-studio"
        }
        val tipoMidia = when (tipo) { 1 -> "audio"; 2 -> "video"; 3 -> "image"; 4 -> "text"; else -> "document" }
        val env = CoordenadorDeHandoff.oferecer(alvoContrato, ativo.uri, ativo.nome, tipoMidia, posUs, intervaloAB, trilhasAtuais)
        CoordenadorDeHandoff.lembrarSessao(abas.map { it.uri }, ativo.uri, posUs, trilhasAtuais, intervaloAB)
        salvarSessaoLocal()
        servico?.fechar()
        encaminhar(EnvioDoPlayer(ativo.uri, ativo.nome, destino, handoffId = env.handoffId, intervalo = intervaloAB, trilhas = trilhasAtuais))
    }
    fun converterOriginal(paraDublar: Boolean = false) = sairComCuidado {
        val posUs = (servico?.estado?.value?.posicao?.toLong() ?: 0L) * 1000L
        val trilhasAtuais = buildMap { trilhaAudio?.let { put("audio", it) } }
        val tipoMidia = when (tipo) { 1 -> "audio"; 2 -> "video"; 3 -> "image"; 4 -> "text"; else -> "document" }
        CoordenadorDeHandoff.oferecer("converter", ativo.uri, ativo.nome, tipoMidia, posUs, intervaloAB, trilhasAtuais)
        CoordenadorDeHandoff.lembrarSessao(abas.map { it.uri }, ativo.uri, posUs, trilhasAtuais, intervaloAB)
        salvarSessaoLocal()
        servico?.fechar()
        if (paraDublar) dublar(ativo.uri) else converter(ativo.uri, intervaloAB)
    }
    val extras: @Composable ColumnScope.() -> Unit = {
        // Ajuste fino: cada formato abre no estúdio que edita esse tipo de arquivo.
        val estudio = when (tipo) {
            1 -> DestinoDoPlayer.MUSICA to "Abrir na Criação Musical"
            2 -> DestinoDoPlayer.VIDEO to "Abrir no Estúdio de Vídeo"
            3 -> DestinoDoPlayer.IMAGEM to "Editar imagem"
            else -> null
        }
        Text(traduz("Ajuste fino no estúdio"), style = MaterialTheme.typography.titleSmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            estudio?.let { (destino, rotulo) -> Button(onClick = { enviar(destino) }) { Text(traduz(rotulo)) } }
            if (tipo == 3) OutlinedButton(onClick = { enviar(DestinoDoPlayer.VIDEO) }) { Text(traduz("Abrir no Estúdio de Vídeo")) }
            if (tipo == 1 || tipo == 2) OutlinedButton(onClick = { converterOriginal(paraDublar = true) }) { Text(traduz("Dublar")) }
            OutlinedButton(onClick = { converterOriginal() }) { Text(traduz("Converter original")) }
        }
        if (abas.count { it.formato shr 8 in 1..2 } > 1) Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = { repetirFila = !repetirFila }) { Text(traduz("Repetir fila") + if (repetirFila) " ✓" else "") }
            TextButton(onClick = { filaAleatoria = !filaAleatoria }) { Text(traduz("Fila aleatória") + if (filaAleatoria) " ✓" else "") }
        }
        PainelDeHandoff(
            ehMidia = tipo == 1 || tipo == 2,
            posicaoAtualUs = { (servico?.estado?.value?.posicao?.toLong() ?: 0L) * 1000L },
            intervalo = intervaloAB,
            aoMudarIntervalo = { intervaloAB = it; salvarSessaoLocal() },
            trilhasDisponiveis = servico?.trilhasDeAudio().orEmpty(),
            trilhaAudioSelecionada = trilhaAudio,
            aoEscolherTrilhaAudio = { id ->
                trilhaAudio = id
                servico?.selecionarTrilhaDeAudio(id)
                salvarSessaoLocal()
            },
            backupNuvemAtivo = estadoLocal.cloudBackupEnabled,
            aoAlternarBackupNuvem = { ligado ->
                estadoLocal = armazenamentoSessao.salvar(estadoLocal.copy(cloudBackupEnabled = ligado))
                val (sincronizado, removido) = runCatching {
                    cloudStore.sincronizarBackupDoPlayer(estadoLocal, limparAoDesativar = !ligado)
                }.getOrElse { false to false }
                avisoBackup = when {
                    ligado && sincronizado -> "Backup de preferências, playlists e sessão ativado no SLT Cloud (sem mídia nem modelos)."
                    !ligado && removido -> "Backup no SLT Cloud desativado e cópias anteriores marcadas para remoção."
                    else -> null
                }
            },
            aoRestaurarNuvem = {
                val (restaurado, achou) = runCatching { cloudStore.restaurarBackupDoPlayer(estadoLocal) }.getOrElse { estadoLocal to false }
                if (achou) {
                    estadoLocal = armazenamentoSessao.salvar(restaurado.copy(cloudBackupEnabled = estadoLocal.cloudBackupEnabled))
                    intervaloAB = estadoLocal.session.selection
                    trilhaAudio = estadoLocal.session.tracks["audio"]
                    if (estadoLocal.session.positionUs > 0L) posicaoParaRestaurarUs = estadoLocal.session.positionUs
                    avisoBackup = "Preferências, playlists e sessão restauradas do SLT Cloud."
                } else {
                    avisoBackup = "Nenhuma sessão ou preferência do Player encontrada no SLT Cloud."
                }
            },
            avisoBackup = avisoBackup,
        )
        PainelTecnicoDoPlayer(metricas) { remoto -> servico?.fechar(); selecionar(remoto) }
        painelDoTema()
    }
    val montar: @Composable (PartesDoPlayer) -> Unit = { partes ->
        MontagemDoPlayer(
            partes = partes,
            telaCheia = telaCheia,
            pip = emPip,
            controlesVisiveis = controlesVisiveis,
            aoInteragir = { toquesNosControles++ },
            barraSuperior = {
                BotaoDeIcone(IconeDoPlayer.VOLTAR, traduz("Voltar"), claro = true, aoTocar = sair)
                Text(ativo.nome, color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1,
                    modifier = Modifier.weight(1f).padding(start = 8.dp))
                // Música e vídeo saem pelo botão ao lado da barra; os demais, por aqui.
                if (tipo !in 1..2) BotaoDeIcone(IconeDoPlayer.SAIR_DA_TELA_CHEIA, traduz("Sair da tela cheia"), claro = true) { telaCheiaPedida = false }
            },
            cabecalho = cabecalho,
            extras = extras,
            espacamento = paleta.espacamentoDp.dp,
        )
    }
    val alternarControles = { controlesVisiveis = !controlesVisiveis }
    when (tipo) {
        1, 2 -> key(ativo) {
            Reproducao(ativo, servico, emPip, entrarEmPip, telaCheia, telaCheia && controlesVisiveis, alternarControles,
                alternarTelaCheia = { telaCheiaPedida = !telaCheia; controlesVisiveis = true },
                abrirNoEstudio = { enviar(if (tipo == 2) DestinoDoPlayer.VIDEO else DestinoDoPlayer.MUSICA) },
                aoAbrirMenu = { menuDaBarra = it },
                escolherAudio = { faixa ->
                    servico?.selecionarFaixa(faixa)
                    if (servico?.estado?.value?.nucleo == false) { trilhaAudio = "track-audio-${faixa.indice}"; salvarSessaoLocal() }
                }, montar = montar)
        }
        3 -> VisualizadorDeImagem(ativo,
            aoEditar = { enviar(DestinoDoPlayer.IMAGEM) },
            aoConverter = ::converterOriginal,
            aoTocarNoVisor = alternarControles,
            montar = montar)
        5 -> Visualizar(ativo, alternarControles, montar)
        6 -> VisualizarDocumento(ativo, montar)
        else -> TextoLocal(ativo, pendentes[ativo.uri], aoEditar = { telaCheiaPedida = false }, montar = montar) { edicao ->
            if (edicao == null) pendentes.remove(ativo.uri) else pendentes[ativo.uri] = edicao
        }
    }
    }
}

/**
 * Monta as partes do arquivo aberto. Em tela cheia o visor ocupa tudo e os controles ficam por
 * cima; fora dela o visor fica fixo no alto, sem rolar, e os ajustes rolam embaixo.
 */
@Composable
private fun MontagemDoPlayer(
    partes: PartesDoPlayer,
    telaCheia: Boolean,
    pip: Boolean,
    controlesVisiveis: Boolean,
    aoInteragir: () -> Unit,
    barraSuperior: @Composable RowScope.() -> Unit,
    cabecalho: @Composable ColumnScope.() -> Unit,
    extras: @Composable ColumnScope.() -> Unit,
    espacamento: Dp,
) {
    val imersivo = telaCheia || pip
    val alturaMaxima = (LocalConfiguration.current.screenHeightDp * .42f).dp
    val tocou = Modifier.pointerInput(Unit) {
        // Qualquer toque mantém os controles à vista por mais um tempo.
        awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); aoInteragir() } }
    }
    if (imersivo) {
        Box(Modifier.fillMaxSize().background(Color.Black).clipToBounds().then(tocou)) {
            partes.visor(this, true)
            if (telaCheia && !pip && controlesVisiveis) Box(Modifier.matchParentSize().safeDrawingPadding()) {
                partes.sobreposicao(this)
                Row(Modifier.align(Alignment.TopCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .7f), Color.Transparent)))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, content = barraSuperior)
            }
        }
        return
    }
    // Fora da tela cheia: cabeçalho, visor e parte fixa em cima; os ajustes rolam no que sobra.
    // Em telas baixas o visor encolhe (até um mínimo) para os ajustes nunca ficarem sem espaço.
    val densidade = LocalDensity.current
    Layout(
        contents = listOf(
            { Column(Modifier.padding(horizontal = 12.dp).padding(top = 6.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp), content = cabecalho) },
            { if (partes.visorForaDaTelaCheia) Box(Modifier.fillMaxSize().clipToBounds().then(tocou)) { partes.visor(this, false) } },
            { partes.fixo?.let { fixo ->
                Column(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp), content = fixo)
                    HorizontalDivider()
                }
            } },
            { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(espacamento)) {
                partes.ajustes(this)
                extras()
            } },
        ),
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
    ) { (cabecalhoM, visorM, fixoM, ajustesM), restricoes ->
        val largura = restricoes.maxWidth
        val altura = restricoes.maxHeight
        val solta = Constraints(maxWidth = largura)
        val cab = cabecalhoM.map { it.measure(solta) }
        val fix = fixoM.map { it.measure(solta) }
        val usados = cab.sumOf { it.height } + fix.sumOf { it.height }
        val ideal = if (visorM.isEmpty()) 0 else with(densidade) {
            val porProporcao = partes.proporcao?.takeIf { it.isFinite() && it > 0f }?.let { (largura / it).toInt() }
            minOf(porProporcao ?: alturaMaxima.roundToPx(), alturaMaxima.roundToPx())
        }
        val minimoDosAjustes = with(densidade) { 168.dp.roundToPx() }
        val minimoDoVisor = minOf(ideal, with(densidade) { 96.dp.roundToPx() })
        val visorAltura = (altura - usados - minimoDosAjustes).coerceIn(minimoDoVisor, maxOf(minimoDoVisor, ideal))
        val vis = visorM.map { it.measure(Constraints.fixed(largura, visorAltura)) }
        val ajustesAltura = (altura - usados - visorAltura).coerceAtLeast(0)
        val aj = ajustesM.map { it.measure(Constraints.fixed(largura, ajustesAltura)) }
        layout(largura, altura) {
            var y = 0
            for (parte in cab + vis + fix + aj) { parte.placeRelative(0, y); y += parte.height }
        }
    }
}

@Composable
private fun ListaDeRecentes(recentes: List<RecenteDoPlayer>, abrir: (RecenteDoPlayer) -> Unit,
    remover: (RecenteDoPlayer) -> Unit, limpar: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(traduz("Abertos recentemente"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (recentes.isNotEmpty()) TextButton(onClick = limpar) { Text(traduz("Limpar lista")) }
    }
    if (recentes.isEmpty()) {
        Text(traduz("Nenhum arquivo aberto ainda. Toque em Abrir arquivo para escolher um vídeo, música, imagem ou documento."),
            style = MaterialTheme.typography.bodyMedium)
        return
    }
    val data = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    for (item in recentes) Row(
        Modifier.fillMaxWidth().clickable { abrir(item) }.padding(vertical = 6.dp)
            .semantics { contentDescription = "${traduz("Abrir")} ${item.nome}" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(iconeDoFormato(item.formato), fontSize = 22.sp, modifier = Modifier.padding(end = 12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.nome, maxLines = 1, style = MaterialTheme.typography.bodyLarge)
            Text(data.format(Date(item.abertoEm)), style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = { remover(item) },
            modifier = Modifier.semantics { contentDescription = "${traduz("Tirar da lista")} ${item.nome}" }) { Text("×") }
    }
}

internal fun iconeDoFormato(formato: Int) = when (formato shr 8) {
    1 -> "♪"
    2 -> "▶"
    3 -> "🖼"
    else -> "📄"
}

@Composable
private fun lembrarServicoDoPlayer(ativo: Boolean): ServicoDoPlayer? {
    val context = LocalContext.current.applicationContext
    var servico by remember { mutableStateOf<ServicoDoPlayer?>(null) }
    DisposableEffect(context, ativo) {
        var descartado = false
        val conexao = object : ServiceConnection {
            override fun onServiceConnected(nome: ComponentName, binder: IBinder) {
                if (!descartado) servico = (binder as? ServicoDoPlayer.Ligacao)?.servico
            }
            override fun onServiceDisconnected(nome: ComponentName) { servico = null }
        }
        val conectado = ativo && context.bindService(Intent(context, ServicoDoPlayer::class.java), conexao, Context.BIND_AUTO_CREATE)
        onDispose {
            descartado = true
            if (conectado) context.unbindService(conexao)
            servico = null
        }
    }
    return servico
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun Reproducao(fonte: Fonte, servico: ServicoDoPlayer?, pip: Boolean, entrarEmPip: ((Float) -> Unit)?,
    telaCheia: Boolean, controlesPorCima: Boolean, aoTocarNoVisor: () -> Unit, alternarTelaCheia: () -> Unit, abrirNoEstudio: () -> Unit,
    aoAbrirMenu: (Boolean) -> Unit, escolherAudio: (FaixaDeReproducao) -> Unit,
    montar: @Composable (PartesDoPlayer) -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activity = LocalActivity.current
    val video = fonte.formato shr 8 == 2
    var geometria by remember(fonte) { mutableStateOf(GeometriaDoVideo()) }
    val estado by (servico?.estado ?: vazioDoPlayer).collectAsState()
    val atual = estado.takeIf { it.uri == fonte.uri } ?: EstadoDoPlayer()
    val apenasAudio by rememberUpdatedState(atual.soAudio)
    // Abriu, tocou: como em qualquer tocador, a música ou o vídeo começa sozinho.
    LaunchedEffect(servico, fonte) { servico?.abrir(fonte, iniciar = true) }
    var esteveEmPip by remember(fonte) { mutableStateOf(false) }
    LaunchedEffect(pip) { if (pip) esteveEmPip = true }
    DisposableEffect(servico, lifecycle, video, pip) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && !pip) esteveEmPip = false
            if (event == Lifecycle.Event.ON_STOP && video && !apenasAudio && activity?.isInPictureInPictureMode != true) {
                if (esteveEmPip) {
                    esteveEmPip = false
                    servico?.fechar()
                } else {
                    servico?.pausar()
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (video) servico?.anexar(null)
        }
    }
    // A música passa pelo núcleo de áudio para o espectro mostrar as bandas reais do som.
    var tentouNucleo by remember(fonte) { mutableStateOf(false) }
    LaunchedEffect(servico, atual.pronto, atual.nucleo, atual.visualizar) {
        val srv = servico ?: return@LaunchedEffect
        if (video) return@LaunchedEffect
        if (atual.pronto && !atual.nucleo && !tentouNucleo) {
            tentouNucleo = true
            srv.alternarNucleo()
        } else if (atual.pronto && atual.nucleo && !atual.visualizar) srv.visualizarAudio(true)
    }
    val contexto = LocalContext.current
    val legendas = remember(fonte.uri) { TarefasDeLegenda.sessao(contexto, fonte.uri) }
    LaunchedEffect(legendas) { if (video) LegendasSalvas.abrir(contexto, fonte.uri, legendas) }
    val acoesDeLegenda = lembrarAcoesDeLegenda(fonte, legendas, video)
    // "Mais opções de legenda" sai da tela cheia e rola até o painel.
    val painelDeLegendas = remember { BringIntoViewRequester() }
    var alturaDosControles by remember { mutableIntStateOf(0) }
    var irAoPainel by remember(fonte) { mutableStateOf(false) }
    var gestosHabilitados by remember { mutableStateOf(true) }
    var zoomVideo by remember(fonte) { mutableStateOf(1f) }
    LaunchedEffect(pip, atual.tocando, atual.proporcao, servico) {
        if (pip && activity != null && servico != null) {
            val aspect = Rational((atual.proporcao.coerceIn(.42f, 2.39f) * 1000).toInt(), 1000)
            runCatching {
                activity.setPictureInPictureParams(
                    PictureInPictureParams.Builder()
                        .setAspectRatio(aspect)
                        .setActions(servico.acoesDePip())
                        .build(),
                )
            }
        }
    }
    val comImagem = video && !atual.soAudio
    val alternar = { if (atual.tocando) servico?.pausar() else servico?.reproduzir() }
    val voltar10 = { servico?.buscar((atual.posicao - 10_000L).coerceAtLeast(0L)) }
    val avancar10 = { servico?.buscar((atual.posicao + 10_000L).coerceAtMost(atual.duracao.coerceAtLeast(0).toLong())) }
    fun tom(passo: Int) {
        val proximo = (atual.semitons.roundToInt() + passo).coerceIn(-12, 12).toFloat()
        servico?.ajustar(semitons = proximo, modo = if (proximo == 0f && atual.cents == 0f) ModoDeTonalidade.MANTER else ModoDeTonalidade.INDEPENDENTE)
    }
    val semitonsAtuais = if (atual.modoDeTonalidade == ModoDeTonalidade.INDEPENDENTE) atual.semitons else 0f

    /** A barra de busca; na música o tom − e + fica nas laterais, como pedido para a tela da música. */
    @Composable
    fun Busca(claro: Boolean) = BarraDeBusca(
        posicaoMs = atual.posicao.toLong(), duracaoMs = atual.duracao.toLong(), habilitada = atual.pronto, claro = claro,
        buscar = { servico?.buscar(it) },
        antes = { if (!comImagem) BotaoDoPlayer("−", claro, atual.pronto && semitonsAtuais > -12f, traduz("Baixar um semitom")) { tom(-1) } },
        depois = {
            if (!comImagem) BotaoDoPlayer("+", claro, atual.pronto && semitonsAtuais < 12f, traduz("Subir um semitom")) { tom(1) }
            // Áudio e legendas também: ao lado da barra, dentro e fora da tela cheia.
            if (!pip && (video || atual.faixas.count { it.tipo == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO } > 1))
                BotaoDeAudio(atual, claro, aoAbrirMenu, escolherAudio)
            if (!pip && comImagem) BotaoDeLegendas(fonte, legendas, acoesDeLegenda, claro, aoAbrirMenu) {
                irAoPainel = true
                if (telaCheia) alternarTelaCheia()
            }
            // A tela cheia fica ao lado da barra, como nos tocadores comuns.
            if (!pip) BotaoDeIcone(if (telaCheia) IconeDoPlayer.SAIR_DA_TELA_CHEIA else IconeDoPlayer.TELA_CHEIA,
                traduz(if (telaCheia) "Sair da tela cheia" else "Tela cheia"), claro, tamanho = 40.dp, aoTocar = alternarTelaCheia)
        },
    )

    @Composable
    fun Transporte(claro: Boolean) = Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        BotaoDeIcone(IconeDoPlayer.PARAR, traduz("Parar"), claro, atual.pronto) { servico?.pausar(); servico?.buscar(0) }
        BotaoDeIcone(IconeDoPlayer.VOLTAR_SEGUNDOS, traduz("Voltar 10 segundos"), claro, atual.pronto, rotulo = "10") { voltar10() }
        BotaoDeIcone(if (atual.tocando) IconeDoPlayer.PAUSAR else IconeDoPlayer.TOCAR, traduz(if (atual.tocando) "Pausar" else "Reproduzir"),
            claro, atual.pronto, tamanho = 52.dp, destaque = true) { alternar() }
        BotaoDeIcone(IconeDoPlayer.AVANCAR_SEGUNDOS, traduz("Avançar 10 segundos"), claro, atual.pronto, rotulo = "10") { avancar10() }
        BotaoDeIcone(IconeDoPlayer.REPETIR, traduz(if (atual.repetir) "Desativar repetição" else "Repetir"), claro, atual.pronto,
            destaque = atual.repetir) { servico?.alternarRepeticao() }
        SeletorDeVelocidade(atual.velocidade, atual.pronto, claro, aoAbrirMenu) { servico?.ajustar(velocidade = it) }
        if (!comImagem) Text(rotuloDoTom(semitonsAtuais), color = if (claro) Color.White else Color.Unspecified,
            style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 6.dp))
    }

    @Composable
    fun Volume(claro: Boolean, modifier: Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        var antesDeSilenciar by remember { mutableStateOf(1f) }
        BotaoDeIcone(if (atual.volume <= 0f) IconeDoPlayer.MUDO else IconeDoPlayer.VOLUME,
            traduz(if (atual.volume <= 0f) "Ativar som" else "Silenciar"), claro) {
            if (atual.volume > 0f) { antesDeSilenciar = atual.volume; servico?.volume(0f) } else servico?.volume(antesDeSilenciar.coerceAtLeast(.05f))
        }
        Slider(
            value = atual.volume, onValueChange = { servico?.volume(it) }, valueRange = 0f..1f,
            colors = if (claro) SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(alpha = .35f)) else SliderDefaults.colors(),
            modifier = Modifier.weight(1f).semantics { contentDescription = traduz("Volume") },
        )
        Text("${(atual.volume * 100).roundToInt()}%", color = if (claro) Color.White else Color.Unspecified,
            style = MaterialTheme.typography.labelMedium)
    }

    montar(PartesDoPlayer(
        visor = { cheio ->
            if (comImagem) CamadaDeGestosDoVideo(
                activity = activity,
                emPip = pip,
                posicaoMs = atual.posicao.toLong(),
                duracaoMs = atual.duracao.toLong(),
                tocando = atual.tocando,
                gestosHabilitados = gestosHabilitados,
                zoom = zoomVideo,
                aoAlterarZoom = { zoomVideo = it },
                aoBuscar = { servico?.buscar(it) },
                aoAlternarReproducao = { alternar() },
                modifier = Modifier.fillMaxSize().background(Color.Black),
                aoTocar = aoTocarNoVisor,
            ) {
                VisorDoPlayer(pip, true, atual.proporcao, atual.alturaDoVideo, geometria, { servico?.anexar(it) }) {
                    // Com os controles à vista, as legendas saem de baixo deles.
                    SobreposicaoDeLegendas(legendas, atual.posicao, Modifier.fillMaxSize(),
                        acimaDe = if (controlesPorCima) with(LocalDensity.current) { alturaDosControles.toDp() } + 28.dp else 0.dp,
                        abaixoDe = if (controlesPorCima) 56.dp else 0.dp)
                }
            } else Column(
                Modifier.fillMaxSize().background(if (cheio) Color.Black else MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 16.dp, vertical = if (cheio) 64.dp else 12.dp),
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (cheio) Text(fonte.nome, color = Color.White, style = MaterialTheme.typography.titleLarge, maxLines = 2,
                    modifier = Modifier.padding(bottom = 24.dp))
                EspectroAnimado(atual, if (cheio) Modifier.fillMaxWidth().height(280.dp) else Modifier.fillMaxWidth().weight(1f), grande = cheio)
            }
            if (atual.carregando && !pip) Text(traduz("Preparando reprodução…"), color = Color.White,
                modifier = Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = .5f)).padding(8.dp))
            atual.erro?.let { Text(traduz(it), color = MaterialTheme.colorScheme.error,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 72.dp).background(Color.Black.copy(alpha = .6f)).padding(8.dp)) }
        },
        sobreposicao = {
            PainelInferior({ alturaDosControles = it }) {
                Busca(claro = true)
                Transporte(claro = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Volume(claro = true, modifier = Modifier.weight(1f))
                    if (video && entrarEmPip != null) BotaoDeIcone(IconeDoPlayer.JANELA_FLUTUANTE, traduz("Janela flutuante"), true) { entrarEmPip(atual.proporcao) }
                    BotaoDeIcone(IconeDoPlayer.ESTUDIO, traduz(if (video) "Abrir no Estúdio de Vídeo" else "Abrir na Criação Musical"), true) { abrirNoEstudio() }
                }
            }
        },
        fixo = {
            Busca(claro = false)
            Transporte(claro = false)
        },
        ajustes = {
            if (atual.carregando) {
                val mib = atual.bytesPreparados?.let { " · ${it / (1024 * 1024)} MiB" }.orEmpty()
                val ffmpeg = atual.preparandoComFfmpeg
                Text(if (ffmpeg != null) traduz("O Android não abriu este arquivo. Preparando com o FFmpeg…") + " $ffmpeg%"
                    else traduz("Preparando reprodução…") + mib)
            }
            atual.erro?.let { Text(traduz(it), color = MaterialTheme.colorScheme.error) }
            AjusteNumerado(traduz("Volume"), atual.volume * 100f, 0f..100f, 1f, { "${it.roundToInt()}%" }) { servico?.volume(it / 100f) }
            AjusteNumerado(traduz("Velocidade"), atual.velocidade, .25f..4f, .05f, ::rotuloDaVelocidade, atual.pronto) {
                servico?.ajustar(velocidade = it)
            }
            if (video) {
                BarraDeGestosEOrientacao(
                    activity = activity,
                    gestosAtivos = gestosHabilitados,
                    aoAlternarGestos = { gestosHabilitados = !gestosHabilitados },
                    zoom = zoomVideo,
                    aoResetarZoom = { zoomVideo = 1f },
                    aoVoltar10s = { voltar10() },
                    aoAvancar10s = { avancar10() },
                )
            }
            var menuDeTonalidade by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(enabled = atual.pronto, onClick = { menuDeTonalidade = true }) {
                    Text("${traduz("Tonalidade")} · ${traduz(atual.modoDeTonalidade.rotulo)}")
                }
                DropdownMenu(expanded = menuDeTonalidade, onDismissRequest = { menuDeTonalidade = false }) {
                    for (modo in ModoDeTonalidade.entries) {
                        DropdownMenuItem(text = { Text(traduz(modo.rotulo)) }, onClick = {
                            menuDeTonalidade = false
                            servico?.ajustar(modo = modo)
                        })
                    }
                }
            }
            if (atual.modoDeTonalidade == ModoDeTonalidade.INDEPENDENTE) {
                AjusteNumerado(traduz("Semitons"), atual.semitons, -12f..12f, 1f, ::rotuloDoTom, atual.pronto) {
                    servico?.ajustar(semitons = it)
                }
                AjusteNumerado(traduz("Centésimos de semitom"), atual.cents, -50f..50f, 1f, { it.roundToInt().toString() }, atual.pronto) {
                    servico?.ajustar(cents = it)
                }
            }
            if (atual.velocidade == .25f || atual.velocidade == 4f) {
                Text(traduz("A qualidade do áudio pode cair nesta velocidade."))
            }
            if (video) {
                PainelDeLegendas(fonte, legendas, acoesDeLegenda, atual.posicao, Modifier.bringIntoViewRequester(painelDeLegendas)) { servico?.buscar(it) }
                LaunchedEffect(irAoPainel) {
                    if (!irAoPainel) return@LaunchedEffect
                    withFrameNanos { }
                    withFrameNanos { }
                    painelDeLegendas.bringIntoView()
                    irAoPainel = false
                }
            }
            PainelDeAudio(atual, servico, video)
            ControlesDeReproducao(fonte, atual, servico, comImagem)
            if (comImagem) AjustesDeVideo(fonte, atual, geometria) { geometria = it }
        },
        proporcao = if (comImagem) atual.proporcao else 2.4f,
    ))
}

private val vazioDoPlayer = kotlinx.coroutines.flow.MutableStateFlow(EstadoDoPlayer())

@Composable
private fun Visualizar(fonte: Fonte, aoTocarNoVisor: () -> Unit, montar: @Composable (PartesDoPlayer) -> Unit) {
    val context = LocalContext.current
    var page by remember(fonte) { mutableIntStateOf(0) }
    var pages by remember(fonte) { mutableIntStateOf(0) }
    var bitmap by remember(fonte) { mutableStateOf<Bitmap?>(null) }
    var error by remember(fonte) { mutableStateOf(false) }
    var zoom by remember(fonte) { mutableFloatStateOf(1f) }
    var deslocamento by remember(fonte) { mutableStateOf(Offset.Zero) }
    var selecionarTexto by remember(fonte) { mutableStateOf(false) }
    var escalaDoTexto by remember(fonte) { mutableFloatStateOf(1f) }
    var textoDaPagina by remember(fonte, page) { mutableStateOf<String?>(null) }
    var glifos by remember(fonte, page) { mutableStateOf<List<GlifoDoPdf>>(emptyList()) }
    var selecaoPdf by remember(fonte, page) { mutableStateOf<SelecaoDaPagina?>(null) }
    var copiado by remember(fonte, page) { mutableStateOf(false) }
    val area = LocalClipboardManager.current
    LaunchedEffect(fonte, page) {
        if (fonte.formato != 0x501) return@LaunchedEffect
        glifos = try { glifosDaPaginaPdf(context, fonte.uri, page + 1) }
        catch (cancelado: CancellationException) { throw cancelado }
        catch (_: Exception) { emptyList() }
    }
    LaunchedEffect(fonte, page) {
        zoom = 1f
        deslocamento = Offset.Zero
        try {
            val (rendered, count) = withContext(Dispatchers.IO) {
                val resolver = context.contentResolver
                when (fonte.formato) {
                    0x501 -> requireNotNull(resolver.openFileDescriptor(fonte.uri, "r")).use { fd ->
                        require(fd.statSize in 1..64L * 1024 * 1024)
                        PdfRenderer(android.os.ParcelFileDescriptor.dup(fd.fileDescriptor)).use { pdf ->
                            pdf.openPage(page).use { p ->
                                val scale = 2000f / maxOf(p.width, p.height)
                                val image = Bitmap.createBitmap((p.width * scale).toInt().coerceAtLeast(1), (p.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                                image.eraseColor(android.graphics.Color.WHITE)
                                p.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                image to pdf.pageCount
                            }
                        }
                    }
                    0x305 -> {
                        val limit = 32 * 1024 * 1024
                        val bytes = requireNotNull(resolver.openInputStream(fonte.uri)).use { it.readBounded(limit + 1) }
                        require(bytes.size <= limit)
                        val dimensions = requireNotNull(JxlCoder.getSize(bytes))
                        require(dimensions.width.toLong() * dimensions.height <= 32L * 1024 * 1024)
                        JxlCoder.decodeSampled(bytes, 1600, 1600, PreferredColorConfig.RGBA_8888) to 0
                    }
                    else -> ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, fonte.uri)) { decoder, info, _ ->
                        val (w, h) = info.size.width to info.size.height
                        require(w.toLong() * h <= 32L * 1024 * 1024)
                        val scale = (1600f / maxOf(w, h)).coerceAtMost(1f)
                        decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                    } to 0
                }
            }
            bitmap = rendered
            pages = count
            error = false
        } catch (cancelado: CancellationException) { throw cancelado }
        catch (_: Exception) { error = true }
    }
    LaunchedEffect(fonte, page, selecionarTexto) {
        if (!selecionarTexto || fonte.formato != 0x501 || textoDaPagina != null) return@LaunchedEffect
        textoDaPagina = try { textoDaPaginaPdf(context, fonte.uri, page + 1) }
        catch (cancelado: CancellationException) { throw cancelado }
        catch (_: Exception) { "" }
    }
    val pdf = fonte.formato == 0x501
    montar(PartesDoPlayer(
        visor = { telaCheia ->
            when {
                error -> Text(traduz("Não foi possível abrir a prévia."), color = if (telaCheia) Color.White else Color.Unspecified,
                    modifier = Modifier.align(Alignment.Center))
                selecionarTexto && pdf -> when (val texto = textoDaPagina) {
                    null -> Text(traduz("Lendo o texto da página…"), color = if (telaCheia) Color.White else Color.Unspecified,
                        modifier = Modifier.align(Alignment.Center))
                    "" -> Text(traduz("Esta página não tem texto selecionável."), color = if (telaCheia) Color.White else Color.Unspecified,
                        modifier = Modifier.align(Alignment.Center).padding(24.dp))
                    else -> LeituraSelecionavel(texto, escalaDoTexto, { escalaDoTexto = it }, telaCheia, descricao = traduz("Texto da página"))
                }
                else -> bitmap?.let { imagem ->
                    Box(Modifier.fillMaxSize().background(Color(0xFF3A3A3A)).clipToBounds()
                        .pointerInput(fonte, page) {
                            detectTapGestures(onTap = {
                                // Um toque fora da seleção a desfaz; sem seleção, mostra ou esconde os controles.
                                if (selecaoPdf != null) selecaoPdf = null else aoTocarNoVisor()
                            }, onDoubleTap = {
                                if (zoom > 1.05f) { zoom = 1f; deslocamento = Offset.Zero } else zoom = 2.5f
                            })
                        }
                        .pointerInput(fonte, page) {
                            detectTransformGestures { _, arraste, escala, _ ->
                                zoom = (zoom * escala).coerceIn(1f, 8f)
                                deslocamento = if (zoom <= 1.01f) Offset.Zero else deslocamento + arraste
                            }
                        }) {
                        // A página e a camada de seleção têm o mesmo tamanho e o mesmo zoom: as letras ficam no lugar.
                        Box(Modifier.align(Alignment.Center)
                            .aspectRatio(imagem.width.toFloat() / imagem.height.coerceAtLeast(1), matchHeightConstraintsFirst = imagem.height >= imagem.width)
                            .graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = deslocamento.x; translationY = deslocamento.y }) {
                            Image(imagem.asImageBitmap(), fonte.nome, Modifier.matchParentSize())
                            if (pdf && glifos.isNotEmpty()) SelecaoNaPaginaPdf(glifos, selecaoPdf, zoom) { copiado = false; selecaoPdf = it }
                        }
                        selecaoPdf?.let { s ->
                            BarraDaSelecaoPdf(
                                copiado = copiado,
                                copiar = {
                                    area.setText(AnnotatedString(SelecaoDoPdf.texto(glifos, s.inicio, s.fim)))
                                    copiado = true
                                },
                                selecionarTudo = { copiado = false; selecaoPdf = SelecaoDaPagina(0, glifos.size - 1) },
                                limpar = { selecaoPdf = null },
                                modifier = Modifier.align(Alignment.TopCenter),
                            )
                        }
                    }
                }
            }
        },
        sobreposicao = {
            FileiraDeBotoesRedondos {
                if (pages > 1) BotaoRedondoDeIcone(IconeDoPlayer.PAGINA_ANTERIOR, traduz("Página anterior")) { if (page > 0) page-- }
                if (pages > 0) Text("${page + 1}/$pages", color = Color.White, style = MaterialTheme.typography.labelLarge)
                if (pages > 1) BotaoRedondoDeIcone(IconeDoPlayer.PROXIMA_PAGINA, traduz("Próxima página")) { if (page + 1 < pages) page++ }
                if (pdf) BotaoRedondoDeIcone(if (selecionarTexto) IconeDoPlayer.VER_PAGINA else IconeDoPlayer.SELECIONAR_TEXTO, traduz(if (selecionarTexto) "Ver a página" else "Ler como texto")) {
                    selecionarTexto = !selecionarTexto
                }
                BotaoRedondoDeIcone(IconeDoPlayer.AJUSTAR, traduz("Ajustar")) { zoom = 1f; deslocamento = Offset.Zero; escalaDoTexto = 1f }
            }
        },
        ajustes = {
            if (pages > 0) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(enabled = page > 0, onClick = { page-- }) { Text("‹") }
                Text("${page + 1} / $pages")
                OutlinedButton(enabled = page + 1 < pages, onClick = { page++ }) { Text("›") }
            }
            if (pdf) OutlinedButton(onClick = { selecionarTexto = !selecionarTexto }, modifier = Modifier.semantics { selected = selecionarTexto }) {
                Text(traduz(if (selecionarTexto) "Ver a página" else "Ler como texto"))
            }
            if (pdf) OutlinedButton(onClick = { EditorDeDocumentoActivity.abrir(context, fonte.uri, fonte.nome) }) { Text(traduz("Editar documento")) }
            if (selecionarTexto) AjusteNumerado(traduz("Tamanho do texto"), escalaDoTexto * 100f, 60f..400f, 5f, { "${it.toInt()}%" }) { escalaDoTexto = it / 100f }
            else AjusteNumerado(traduz("Zoom"), zoom * 100f, 100f..800f, 10f, { "${it.toInt()}%" }) {
                zoom = it / 100f
                if (zoom <= 1.01f) deslocamento = Offset.Zero
            }
            if (pages > 0 && pdf) {
                TextoDaPaginaPdf(fonte, page)
                BuscaNoPdf(fonte) { page = it - 1 }
            }
        },
        proporcao = bitmap?.let { it.width.toFloat() / it.height.coerceAtLeast(1) },
    ))
}

@Composable
private fun TextoDaPaginaPdf(fonte: Fonte, pagina: Int) {
    val contexto = LocalContext.current
    var aberto by remember(fonte) { mutableStateOf(false) }
    var texto by remember(fonte, pagina) { mutableStateOf<String?>(null) }
    var erro by remember(fonte, pagina) { mutableStateOf(false) }
    LaunchedEffect(fonte, pagina, aberto) {
        if (!aberto || texto != null) return@LaunchedEffect
        try { texto = textoDaPaginaPdf(contexto, fonte.uri, pagina + 1) }
        catch (cancelado: CancellationException) { throw cancelado }
        catch (_: Exception) { erro = true }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { aberto = !aberto }, modifier = Modifier.semantics { selected = aberto }) {
            Text(traduz("Texto da página"))
        }
        OutlinedButton(onClick = {
            runCatching { imprimirPdf(contexto, fonte.uri, fonte.nome) }.onFailure { erro = true }
        }) { Text(traduz("Imprimir")) }
    }
    if (!aberto) return
    when {
        erro -> Text(traduz("Não foi possível ler o texto desta página."))
        texto == null -> Text(traduz("Lendo o texto da página…"))
        texto!!.isEmpty() -> Text(traduz("Esta página não tem texto selecionável."))
        else -> androidx.compose.foundation.text.selection.SelectionContainer {
            Text(texto!!, Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState())
                .semantics { contentDescription = traduz("Texto da página") })
        }
    }
}

@Composable
private fun BuscaNoPdf(fonte: Fonte, irPara: (Int) -> Unit) {
    val contexto = LocalContext.current
    var consulta by remember(fonte) { mutableStateOf("") }
    var buscando by remember(fonte) { mutableStateOf<String?>(null) }
    var resultados by remember(fonte) { mutableStateOf<List<Int>?>(null) }
    var indice by remember(fonte) { mutableIntStateOf(0) }
    var erro by remember(fonte) { mutableStateOf(false) }
    LaunchedEffect(fonte, buscando) {
        val termo = buscando ?: return@LaunchedEffect
        try {
            val paginas = buscarNoPdf(contexto, fonte.uri, termo)
            resultados = paginas
            indice = 0
            paginas.firstOrNull()?.let(irPara)
        } catch (cancelado: CancellationException) { throw cancelado }
        catch (_: Exception) { erro = true }
        buscando = null
    }
    OutlinedTextField(value = consulta, onValueChange = { if (it.length <= 256) consulta = it },
        label = { Text(traduz("Buscar no PDF")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = consulta.isNotBlank() && buscando == null, onClick = {
            erro = false
            resultados = null
            buscando = consulta.trim()
        }) { Text(traduz("Buscar")) }
        if (buscando != null) TextButton(onClick = { buscando = null }) { Text(traduz("Cancelar")) }
        val paginas = resultados.orEmpty()
        if (paginas.isNotEmpty()) {
            OutlinedButton(enabled = indice > 0, onClick = { irPara(paginas[--indice]) }) { Text("‹") }
            Text("${indice + 1} / ${paginas.size}")
            OutlinedButton(enabled = indice + 1 < paginas.size, onClick = { irPara(paginas[++indice]) }) { Text("›") }
        }
    }
    if (resultados?.isEmpty() == true) Text(traduz("Nenhum resultado"))
    if (erro) Text(traduz("Não foi possível buscar no PDF."))
}

@Composable
private fun TextoLocal(fonte: Fonte, pendente: EdicaoPendente?, aoEditar: () -> Unit, montar: @Composable (PartesDoPlayer) -> Unit,
    lembrar: (EdicaoPendente?) -> Unit) {
    val pendenteAtual by rememberUpdatedState(pendente)
    val alterado: (Boolean) -> Unit = {}
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val detectado = fonte.formato shr 8 == 4
    var legado by remember(fonte) { mutableStateOf(0) }
    var documento by remember(fonte, legado) { mutableStateOf<DocumentoDeTextoDoPlayer?>(null) }
    var texto by remember(fonte, legado) { mutableStateOf("") }
    var salvo by remember(fonte, legado) { mutableStateOf("") }
    var salvando by remember(fonte) { mutableStateOf(false) }
    var estado by remember(fonte, legado) { mutableStateOf<String?>(null) }
    var menu by remember(fonte) { mutableStateOf(false) }
    val rascunhos = remember { RascunhosDoPlayer(File(context.filesDir, "player/rascunhos")) }
    var chave by remember(fonte, legado) { mutableStateOf<String?>(null) }
    var recuperado by remember(fonte, legado) { mutableStateOf<RascunhoDoPlayer?>(null) }
    var editado by remember(fonte, legado) { mutableStateOf(false) }
    var selecao by remember(fonte, legado) { mutableStateOf(TextRange.Zero) }
    var historico by remember(fonte, legado) { mutableStateOf<HistoricoDeTexto?>(null) }
    var versao by remember(fonte, legado) { mutableIntStateOf(0) }
    var revisao by remember(fonte, legado) { mutableStateOf<Pair<Boolean, String>?>(null) }
    var revisaoNoOriginal by remember(fonte, legado) { mutableStateOf(false) }
    var carimbo by remember(fonte, legado) { mutableStateOf<Pair<Long, Long>?>(null) }
    var conflito by remember(fonte, legado) { mutableStateOf(false) }
    var grande by remember(fonte) { mutableStateOf<LeitorDeTextoGrande.Disposicao?>(null) }
    val ferramentas = remember { FerramentasDeTexto() }
    val reabrir = { bytes: ByteArray ->
        if (legado != 0) DocumentoDeTextoDoPlayer.abrirLegado(bytes, legado) else DocumentoDeTextoDoPlayer.abrir(bytes, fonte.formato)
    }
    /** Grava por cima do original, confere relendo e, se a releitura divergir, devolve os bytes anteriores. */
    val salvarNoOriginal = { ignorarConflito: Boolean ->
        val aberto = documento
        if (aberto != null && !salvando) {
            val edicao = texto
            salvando = true
            scope.launch {
                try {
                    val atual = withContext(Dispatchers.IO) { carimboDe(context, fonte.uri) }
                    if (!ignorarConflito && carimbo != null && atual != null && atual != carimbo) {
                        conflito = true
                        return@launch
                    }
                    val bytes = withContext(Dispatchers.IO) {
                        val novos = aberto.copia(edicao)
                        val resolver = context.contentResolver
                        val anteriores = requireNotNull(resolver.openInputStream(fonte.uri)).use { it.readBounded(DocumentoDeTextoDoPlayer.LIMITE + 1) }
                        requireNotNull(resolver.openOutputStream(fonte.uri, "wt")).use { it.write(novos) }
                        val relidos = requireNotNull(resolver.openInputStream(fonte.uri)).use { it.readBounded(novos.size + 1) }
                        if (!relidos.contentEquals(novos)) {
                            runCatching { requireNotNull(resolver.openOutputStream(fonte.uri, "wt")).use { it.write(anteriores) } }
                            error("releitura divergente")
                        }
                        novos
                    }
                    documento = reabrir(bytes)
                    salvo = edicao
                    carimbo = withContext(Dispatchers.IO) { carimboDe(context, fonte.uri) }
                    alterado(texto != edicao)
                    estado = "Arquivo salvo"
                    chave?.let { anterior -> withContext(Dispatchers.IO) { runCatching { rascunhos.apagar(anterior) } } }
                    chave = RascunhosDoPlayer.chave(bytes, fonte.nome, legado)
                    recuperado = null
                } catch (cancelado: CancellationException) { throw cancelado }
                catch (erro: DocumentoDeTextoDoPlayer.SemRepresentacao) { estado = erro.message }
                catch (_: SecurityException) { estado = "Sem permissão para gravar no arquivo original. Salve uma cópia." }
                catch (_: Exception) { estado = "Não foi possível salvar o arquivo." }
                finally { salvando = false }
            }
        }
    }
    val editar = { valor: String ->
        texto = valor
        editado = true
        historico?.registrar(valor, System.currentTimeMillis())
        versao++
        alterado(valor != salvo)
    }
    /** Troca o texto inteiro como um passo próprio do histórico. */
    val aplicar = { valor: String ->
        texto = valor
        editado = true
        historico?.registrar(valor, System.currentTimeMillis(), agrupar = false)
        versao++
        alterado(valor != salvo)
    }
    val escolherDestino = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { arvore ->
        val aberto = documento
        if (arvore == null || aberto == null || salvando) return@rememberLauncherForActivityResult
        val edicao = texto
        salvando = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val bytes = aberto.copia(edicao)
                    val resolver = context.contentResolver
                    val pasta = DocumentsContract.buildDocumentUriUsingTree(arvore, DocumentsContract.getTreeDocumentId(arvore))
                    val nome = fonte.nome.replace('/', '_').replace('\\', '_')
                    val base = nome.substringBeforeLast('.', nome).take(160).ifBlank { "texto" }
                    val extensao = nome.substringAfterLast('.', "txt").take(12).ifBlank { "txt" }
                    val destino = requireNotNull(DocumentsContract.createDocument(resolver, pasta, "text/plain", "$base-copia.$extensao"))
                    require(destino != fonte.uri && (destino.authority != fonte.uri.authority ||
                        !DocumentsContract.isDocumentUri(context, fonte.uri) ||
                        DocumentsContract.getDocumentId(destino) != DocumentsContract.getDocumentId(fonte.uri)))
                    try { requireNotNull(resolver.openOutputStream(destino, "w")).use { it.write(bytes) } }
                    catch (erro: Exception) {
                        runCatching { DocumentsContract.deleteDocument(resolver, destino) }
                        throw erro
                    }
                }
                salvo = edicao
                alterado(texto != edicao)
                estado = "Cópia salva"
                chave?.let { atual -> if (texto == edicao) withContext(Dispatchers.IO) { runCatching { rascunhos.apagar(atual) } } }
                recuperado = null
            } catch (cancelado: CancellationException) { throw cancelado }
            catch (erro: DocumentoDeTextoDoPlayer.SemRepresentacao) { estado = erro.message }
            catch (_: Exception) { estado = "Não foi possível salvar a cópia do texto." }
            finally { salvando = false }
        }
    }
    val salvarComo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { destino ->
        val aberto = documento
        if (destino == null || aberto == null || salvando) return@rememberLauncherForActivityResult
        val edicao = texto
        salvando = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    require(destino != fonte.uri)
                    val resolver = context.contentResolver
                    requireNotNull(resolver.openOutputStream(destino, "wt")).use { it.write(aberto.copia(edicao)) }
                }
                salvo = edicao
                estado = "Arquivo salvo como cópia"
                chave?.let { atual -> if (texto == edicao) withContext(Dispatchers.IO) { runCatching { rascunhos.apagar(atual) } } }
                recuperado = null
            } catch (cancelado: CancellationException) { throw cancelado }
            catch (erro: DocumentoDeTextoDoPlayer.SemRepresentacao) { estado = erro.message }
            catch (_: Exception) { estado = "Não foi possível salvar a cópia do texto." }
            finally { salvando = false }
        }
    }
    var revisaoComo by remember(fonte, legado) { mutableStateOf(false) }
    LaunchedEffect(fonte, legado) {
        if (legado == 0 && !detectado) {
            estado = "Não há prévia para este formato ou tamanho de arquivo."
            return@LaunchedEffect
        }
        try {
            if (legado == 0) {
                val (tamanho, cabeca) = withContext(Dispatchers.IO) {
                    val tamanho = context.contentResolver.openFileDescriptor(fonte.uri, "r")?.use { it.statSize } ?: -1L
                    tamanho to if (tamanho > DocumentoDeTextoDoPlayer.LIMITE)
                        requireNotNull(context.contentResolver.openInputStream(fonte.uri)).use { it.readBounded(4) } else ByteArray(0)
                }
                if (tamanho > DocumentoDeTextoDoPlayer.LIMITE) {
                    grande = LeitorDeTextoGrande.detectar(cabeca, tamanho)
                    return@LaunchedEffect
                }
            }
            grande = null
            val (aberto, identificacao) = withContext(Dispatchers.IO) {
                val bytes = requireNotNull(context.contentResolver.openInputStream(fonte.uri)).use {
                    it.readBounded(DocumentoDeTextoDoPlayer.LIMITE + 1)
                }
                val documentoAberto = if (legado != 0) DocumentoDeTextoDoPlayer.abrirLegado(bytes, legado)
                else DocumentoDeTextoDoPlayer.abrir(bytes, fonte.formato)
                documentoAberto to RascunhosDoPlayer.chave(bytes, fonte.nome, legado)
            }
            documento = aberto
            salvo = aberto.texto
            // Alterações guardadas na aba voltam antes de qualquer suspensão, para não serem apagadas.
            val guardada = pendenteAtual?.takeIf { it.legado == legado && it.texto != aberto.texto && !aberto.misturado }
            texto = guardada?.texto ?: aberto.texto
            editado = guardada != null
            historico = HistoricoDeTexto(aberto.texto).also { if (guardada != null) it.registrar(guardada.texto, System.currentTimeMillis(), agrupar = false) }
            carimbo = withContext(Dispatchers.IO) { carimboDe(context, fonte.uri) }
            if (!aberto.misturado && guardada == null) {
                chave = identificacao
                recuperado = withContext(Dispatchers.IO) {
                    runCatching { rascunhos.recuperar(identificacao, aberto.texto, System.currentTimeMillis()) }.getOrNull()
                }
            }
        } catch (cancelado: CancellationException) { throw cancelado }
        catch (_: Exception) {
            estado = if (legado != 0) "Os bytes do arquivo não são válidos nesta codificação." else "O texto é inválido ou excede 2 MiB."
        }
    }
    LaunchedEffect(documento, texto, salvo) {
        if (documento != null) lembrar(if (texto != salvo) EdicaoPendente(legado, texto) else null)
    }
    LaunchedEffect(texto, editado) {
        val atual = chave ?: return@LaunchedEffect
        if (!editado) return@LaunchedEffect
        delay(800)
        val conteudo = texto
        val nome = fonte.nome
        val limpo = conteudo == salvo
        withContext(Dispatchers.IO) {
            runCatching {
                if (limpo) rascunhos.apagar(atual)
                else rascunhos.guardar(RascunhoDoPlayer(atual, nome, conteudo, System.currentTimeMillis()))
            }
        }
    }
    var escalaDeLeitura by remember(fonte) { mutableFloatStateOf(1f) }
    val disposicaoGrande = grande
    montar(PartesDoPlayer(
        visor = { telaCheia ->
            val aberto = documento
            when {
                disposicaoGrande != null -> Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
                    .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = if (telaCheia) 56.dp else 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) { TextoGrande(fonte, disposicaoGrande) }
                aberto != null -> LeituraSelecionavel(texto, escalaDeLeitura, { escalaDeLeitura = it }, telaCheia, descricao = traduz("Leitura"))
                else -> Text(traduz(estado ?: "Carregando…"), color = if (telaCheia) Color.White else Color.Unspecified,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp))
            }
        },
        sobreposicao = {
            FileiraDeBotoesRedondos {
                BotaoRedondo("A−", traduz("Diminuir o texto")) { escalaDeLeitura = (escalaDeLeitura / 1.15f).coerceAtLeast(.6f) }
                BotaoRedondo("A+", traduz("Aumentar o texto")) { escalaDeLeitura = (escalaDeLeitura * 1.15f).coerceAtMost(4f) }
                if (documento != null && disposicaoGrande == null) BotaoRedondoDeIcone(IconeDoPlayer.EDITAR, traduz("Editar"), aoTocar = aoEditar)
            }
        },
        ajustes = ajustes@{
        if (fonte.nome.substringAfterLast('.', "").lowercase() in setOf("txt", "md", "markdown"))
            OutlinedButton(onClick = { EditorDeDocumentoActivity.abrir(context, fonte.uri, fonte.nome) }) { Text(traduz("Editar documento")) }
        Row {
            OutlinedButton(enabled = !salvando && texto == salvo, onClick = { menu = true }) {
                val nome = DocumentoDeTextoDoPlayer.CODIFICACOES.firstOrNull { it.first == legado }?.second
                Text(traduz(if (detectado || legado != 0) "Codificação" else "Abrir como texto") + ": " + (nome ?: traduz("Detectada")))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (detectado) DropdownMenuItem(text = { Text(traduz("Detectada")) }, onClick = { menu = false; legado = 0 })
                for ((id, nome) in DocumentoDeTextoDoPlayer.CODIFICACOES)
                    DropdownMenuItem(text = { Text(nome) }, onClick = { menu = false; legado = id })
            }
        }
        if (grande != null) return@ajustes
        recuperado?.let { rascunho ->
            Text(traduz("Rascunho de recuperação encontrado") + " · " +
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(rascunho.salvoEm)))
            Row {
                OutlinedButton(enabled = !salvando, onClick = {
                    aplicar(rascunho.texto)
                    recuperado = null
                    estado = "Rascunho restaurado. Salve uma cópia para guardá-lo em arquivo."
                }) { Text(traduz("Restaurar rascunho")) }
                OutlinedButton(onClick = {
                    val atual = chave
                    if (atual != null && texto == salvo) scope.launch(Dispatchers.IO) { runCatching { rascunhos.apagar(atual) } }
                    recuperado = null
                }) { Text(traduz("Descartar rascunho")) }
            }
        }
        documento?.let { aberto ->
            val somenteLeitura = aberto.misturado || !aberto.exato || salvando
            EditorDeTexto(
                nome = fonte.nome,
                texto = texto,
                selecao = selecao,
                somenteLeitura = somenteLeitura,
                historico = historico,
                versao = versao,
                ferramentas = ferramentas,
                aoDigitar = { valor, novaSelecao ->
                    if (valor.length <= DocumentoDeTextoDoPlayer.LIMITE) {
                        if (valor != texto) editar(valor)
                        selecao = novaSelecao
                    }
                },
                aoAplicar = { valor, novaSelecao ->
                    aplicar(valor)
                    selecao = novaSelecao
                },
                aoRestaurar = { valor ->
                    texto = valor
                    editado = true
                    versao++
                    selecao = TextRange(valor.length)
                    alterado(valor != salvo)
                },
                aoSelecionar = { selecao = it },
                aviso = { estado = it },
            )
            if (aberto.misturado) Text(traduz("Texto somente para leitura porque contém quebras de linha diferentes. A cópia preserva os bytes."))
            if (!aberto.exato) Text(traduz("Esta codificação não reproduz os mesmos bytes do arquivo. O texto abre somente para leitura."))
            if (!somenteLeitura && texto != salvo) OutlinedButton(onClick = {
                val (antes, depois) = salvo to texto
                scope.launch {
                    revisao = try {
                        val (status, diff) = withContext(Dispatchers.Default) { ferramentas.diferencas(antes, depois) }
                        (status == FerramentasDeTexto.LIMITE) to diff
                    } catch (cancelado: CancellationException) { throw cancelado }
                    catch (_: Exception) { false to traduz("Não foi possível mostrar as diferenças. Salvar mesmo assim?") }
                    revisaoNoOriginal = true
                    revisaoComo = false
                }
            }) { Text(traduz("Salvar no original")) }
            OutlinedButton(enabled = !salvando, onClick = {
                if (texto == salvo) escolherDestino.launch(null)
                else {
                    val (antes, depois) = salvo to texto
                    scope.launch {
                        revisao = try {
                            val (status, diff) = withContext(Dispatchers.Default) { ferramentas.diferencas(antes, depois) }
                            (status == FerramentasDeTexto.LIMITE) to diff
                        } catch (cancelado: CancellationException) { throw cancelado }
                        catch (_: Exception) { false to traduz("Não foi possível mostrar as diferenças. Salvar a cópia mesmo assim?") }
                        revisaoNoOriginal = false
                        revisaoComo = false
                    }
                }
            }) { Text(traduz("Salvar cópia do texto")) }
            OutlinedButton(enabled = !salvando, onClick = {
                if (texto == salvo) salvarComo.launch(fonte.nome)
                else {
                    val (antes, depois) = salvo to texto
                    scope.launch {
                        revisao = try {
                            val (status, diff) = withContext(Dispatchers.Default) { ferramentas.diferencas(antes, depois) }
                            (status == FerramentasDeTexto.LIMITE) to diff
                        } catch (cancelado: CancellationException) { throw cancelado }
                        catch (_: Exception) { false to traduz("Não foi possível mostrar as diferenças. Salvar a cópia mesmo assim?") }
                        revisaoNoOriginal = false
                        revisaoComo = true
                    }
                }
            }) { Text(traduz("Salvar como")) }
        }
        revisao?.let { (limitada, diff) ->
            AlertDialog(
                onDismissRequest = { revisao = null },
                title = { Text(traduz("Revisar alterações antes de salvar")) },
                text = {
                    Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                        if (limitada) Text(traduz("Há alterações demais para mostrar todas. O resumo exibe o início."))
                        Text(diff, fontFamily = FontFamily.Monospace, modifier = Modifier.horizontalScroll(rememberScrollState())
                            .semantics { contentDescription = "Diferenças" })
                    }
                },
                confirmButton = { TextButton(onClick = {
                    revisao = null
                    when {
                        revisaoNoOriginal -> salvarNoOriginal(false)
                        revisaoComo -> salvarComo.launch(fonte.nome)
                        else -> escolherDestino.launch(null)
                    }
                }) { Text(traduz("Confirmar e salvar")) } },
                dismissButton = { TextButton(onClick = { revisao = null }) { Text(traduz("Voltar à edição")) } },
            )
        }
        if (conflito) AlertDialog(
            onDismissRequest = { conflito = false },
            title = { Text(traduz("O arquivo mudou desde que foi aberto")) },
            text = { Text(traduz("Outro aplicativo alterou o arquivo. Salvar por cima apaga essa alteração.")) },
            confirmButton = { TextButton(onClick = { conflito = false; salvarNoOriginal(true) }) { Text(traduz("Salvar por cima")) } },
            dismissButton = {
                Row {
                    TextButton(onClick = { conflito = false; escolherDestino.launch(null) }) { Text(traduz("Salvar cópia do texto")) }
                    TextButton(onClick = { conflito = false }) { Text(traduz("Voltar à edição")) }
                }
            },
        )
        estado?.let { Text(traduz(it)) }
        },
        visorForaDaTelaCheia = disposicaoGrande != null,
    ))
}

/** Tamanho e data de alteração do documento, para notar mudanças feitas por outro aplicativo. */
private fun carimboDe(context: Context, uri: Uri): Pair<Long, Long>? {
    // Provedores de documentos usam COLUMN_LAST_MODIFIED; a MediaStore, DATE_MODIFIED. Sem data, fica só o tamanho.
    for (colunas in listOf(
        arrayOf(OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED),
        arrayOf(OpenableColumns.SIZE, android.provider.MediaStore.MediaColumns.DATE_MODIFIED),
        arrayOf(OpenableColumns.SIZE),
    )) {
        val lido = runCatching {
            context.contentResolver.query(uri, colunas, null, null, null)?.use {
                if (!it.moveToFirst()) null
                else (if (it.isNull(0)) -1L else it.getLong(0)) to (if (it.columnCount < 2 || it.isNull(1)) -1L else it.getLong(1))
            }
        }.getOrNull()
        if (lido != null) return lido
    }
    return null
}

@Composable
private fun TextoGrande(fonte: Fonte, disposicao: LeitorDeTextoGrande.Disposicao) {
    val context = LocalContext.current
    var parte by remember(fonte) { mutableIntStateOf(0) }
    var texto by remember(fonte, parte) { mutableStateOf<String?>(null) }
    var erro by remember(fonte, parte) { mutableStateOf(false) }
    LaunchedEffect(fonte, parte) {
        try {
            texto = withContext(Dispatchers.IO) {
                LeitorDeTextoGrande.ler({ requireNotNull(context.contentResolver.openInputStream(fonte.uri)) }, disposicao, parte)
            }
        } catch (cancelado: CancellationException) { throw cancelado }
        catch (_: Exception) { erro = true }
    }
    Text(traduz("Arquivo grande: leitura em partes, somente para leitura."))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(enabled = parte > 0, onClick = { parte = 0 }) { Text(traduz("Início")) }
        OutlinedButton(enabled = parte > 0, onClick = { parte-- }) { Text("‹") }
        Text(traduz("Parte {0} de {1}").replace("{0}", (parte + 1).toString()).replace("{1}", disposicao.partes.toString()),
            Modifier.align(Alignment.CenterVertically))
        OutlinedButton(enabled = parte + 1 < disposicao.partes, onClick = { parte++ }) { Text("›") }
        OutlinedButton(enabled = parte + 1 < disposicao.partes, onClick = { parte = disposicao.partes - 1 }) { Text(traduz("Fim")) }
    }
    when {
        erro -> Text(traduz("Não foi possível ler esta parte do arquivo."))
        texto == null -> Text(traduz("Carregando…"))
        else -> androidx.compose.foundation.text.selection.SelectionContainer {
            Text(texto!!, Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState())
                .horizontalScroll(rememberScrollState()).semantics { contentDescription = traduz("Texto") },
                fontFamily = FontFamily.Monospace)
        }
    }
}

/** Arquivo aberto numa aba do Player. */
internal data class AbaDoPlayer(val uri: Uri, val nome: String, val formato: Int)

/** Texto alterado e ainda não salvo de uma aba, na codificação em que foi editado. */
internal data class EdicaoPendente(val legado: Int, val texto: String)
