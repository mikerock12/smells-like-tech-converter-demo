package br.com.smellsliketech.converter.ui

import br.com.smellsliketech.converter.traduzNumerada
import br.com.smellsliketech.converter.traduz
import br.com.smellsliketech.converter.player.DestinoDoPlayer
import br.com.smellsliketech.converter.player.TelaPlayer

import br.com.smellsliketech.converter.conversao.Repeticoes
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import br.com.smellsliketech.converter.BuildConfig
import br.com.smellsliketech.converter.conversao.Andamento
import br.com.smellsliketech.converter.conversao.CompressaoPdf
import br.com.smellsliketech.converter.conversao.Encaixe
import br.com.smellsliketech.converter.conversao.Entrada
import br.com.smellsliketech.converter.conversao.Ferramenta
import br.com.smellsliketech.converter.conversao.Listas
import br.com.smellsliketech.converter.conversao.ModeloWhisper
import br.com.smellsliketech.converter.conversao.ModelosWhisper
import br.com.smellsliketech.converter.conversao.ModoDeDividir
import br.com.smellsliketech.converter.conversao.Opcoes
import br.com.smellsliketech.converter.conversao.PerfisJxl
import br.com.smellsliketech.converter.conversao.Proporcao
import br.com.smellsliketech.converter.conversao.RecuperacaoDeTrabalho
import br.com.smellsliketech.converter.conversao.Relogio
import br.com.smellsliketech.converter.conversao.Resultado
import br.com.smellsliketech.converter.conversao.Tipo
import br.com.smellsliketech.converter.conversao.textoDoAndamento
import br.com.smellsliketech.converter.conversao.Transcricao
import br.com.smellsliketech.converter.conversao.VolumeIgual
import br.com.smellsliketech.converter.licenca.Acesso
import br.com.smellsliketech.converter.licenca.ReciboDaPlay
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private const val POLITICA_DE_PRIVACIDADE = "https://converter.smellsliketech.com.br/privacidade"
private const val CODIGO_ABERTO = "https://converter.smellsliketech.com.br/codigo-aberto"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Oficina(modelo: OficinaViewModel, escolherPasta: () -> Unit, escolher: (Array<String>) -> Unit) {
    val escolherArquivos = { escolher(arrayOf("*/*")) }
    val contextoRaiz = LocalContext.current
    var confirmarSaidaComTrabalho by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        modelo.verificarRecuperacaoPendente()
    }

    if (modelo.trabalhosRecuperaveis.isNotEmpty()) {
        val pendentes = modelo.trabalhosRecuperaveis
        val foiQueda = pendentes.any { it.estado == RecuperacaoDeTrabalho.ESTADO_RODANDO }
        val resumo = RecuperacaoDeTrabalho.descrever(pendentes)
        AlertDialog(
            onDismissRequest = { /* Escolha explícita: continuar ou descartar */ },
            title = {
                Text(
                    traduz(
                        if (foiQueda) "O aplicativo foi fechado inesperadamente"
                        else "Trabalho pausado para continuar depois",
                    ),
                )
            },
            text = {
                Text(
                    if (foiQueda) {
                        "${traduz("O aplicativo foi fechado inesperadamente enquanto executava:")}\n\n• $resumo\n\n${traduz("Deseja continuar de onde parou?")}"
                    } else {
                        "${traduz("Há um processo pausado para continuar depois:")}\n\n• $resumo\n\n${traduz("Deseja retomar agora?")}"
                    },
                )
            },
            confirmButton = {
                Button(onClick = { modelo.retomarRecuperaveis(pendentes) }) {
                    Text(traduz("Continuar agora"))
                }
            },
            dismissButton = {
                TextButton(onClick = { modelo.descartarRecuperaveis() }) {
                    Text(traduz("Descartar"))
                }
            },
        )
    }

    if (confirmarSaidaComTrabalho) {
        val descricao = modelo.resumoTrabalhoEmAndamento()
        AlertDialog(
            onDismissRequest = { confirmarSaidaComTrabalho = false },
            title = { Text(traduz("Trabalho em andamento")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "${traduz("O aplicativo está trabalhando em segundo plano em")} “$descricao”.\n\n${traduz("O trabalho pode continuar em segundo plano depois de fechar: ele termina e se encerra sozinho, com o andamento na notificação.")}",
                    )
                    Button(
                        onClick = {
                            confirmarSaidaComTrabalho = false
                            contextoRaiz.atividade()?.finish()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(traduz("Fechar e continuar em segundo plano"))
                    }
                    OutlinedButton(
                        onClick = {
                            confirmarSaidaComTrabalho = false
                            modelo.pausarTudoParaContinuarDepois()
                            contextoRaiz.atividade()?.finish()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(traduz("Pausar p/ continuar depois e fechar"))
                    }
                    OutlinedButton(
                        onClick = {
                            confirmarSaidaComTrabalho = false
                            modelo.cancelarTudoELimpar()
                            contextoRaiz.atividade()?.finish()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(traduz("Cancelar e fechar"))
                    }
                    TextButton(
                        onClick = { confirmarSaidaComTrabalho = false },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(traduz("Continuar rodando"))
                    }
                }
            },
            confirmButton = {},
        )
    }

    if (modelo.mostrarLicenca) {
        BackHandler { modelo.mostrarLicenca = false }
        TelaDaLicenca(modelo) { modelo.mostrarLicenca = false }
        return
    }
    if (modelo.mostrarModelos) {
        BackHandler { modelo.mostrarModelos = false }
        TelaDosModelos(modelo) { modelo.mostrarModelos = false }
        return
    }
    if (modelo.mostrarCloudSync) {
        TelaCloudSync(
            ticketRecebido = modelo.cloudSyncTicket,
            consumirTicket = { modelo.cloudSyncTicket = null },
            abrirProjeto = { moduleId, projectId ->
                modelo.mostrarCloudSync = false
                when (moduleId) {
                    "music-studio" -> modelo.tela = OficinaViewModel.Tela.MUSICA
                    "stickers" -> modelo.mostrarFigurinhas = true
                    "video-studio" -> {
                        modelo.projetoDeVideoParaAbrir = projectId
                        modelo.tela = OficinaViewModel.Tela.ESTUDIO
                    }
                    "image-editor" -> {
                        modelo.projetoDeImagemParaAbrir = projectId
                        modelo.tela = OficinaViewModel.Tela.IMAGEM
                    }
                }
            },
            voltar = { modelo.mostrarCloudSync = false },
        )
        return
    }
    if (modelo.mostrarFigurinhas) {
        TelaDasFigurinhas(
            viewModel(),
            podeCriar = modelo.situacao.podeConverter,
            abrirLicenca = { modelo.mostrarLicenca = true },
            abrirModelos = { modelo.mostrarModelos = true },
            voltar = { modelo.mostrarFigurinhas = false },
        )
        return
    }
    modelo.textoParaNarrar?.let { inicial -> DialogoDeNarracao(modelo, inicial, aoFechar = { modelo.textoParaNarrar = null }) }
    fun voltarDoEstudio(destino: DestinoDoPlayer) {
        val envio = modelo.envioDoPlayer?.takeIf { it.destino == destino }
        val avulso = envio != null && modelo.envioDoPlayerAvulso
        if (envio != null) { modelo.envioDoPlayer = null; modelo.envioDoPlayerAvulso = false }
        // Veio do Player avulso: o arquivo reabre lá, e o Converter volta à tela inicial.
        if (avulso) br.com.smellsliketech.converter.player.PlayerActivity.abrir(contextoRaiz, envio!!.uri)
        modelo.tela = if (envio != null && !avulso) OficinaViewModel.Tela.PLAYER else OficinaViewModel.Tela.INICIO
    }
    fun marcarEnvioImportado() { modelo.envioDoPlayer = modelo.envioDoPlayer?.copy(importado = true) }

    when (modelo.tela) {
        OficinaViewModel.Tela.INICIO -> {
            BackHandler(enabled = modelo.temTrabalhoEmAndamento()) {
                confirmarSaidaComTrabalho = true
            }
            TelaInicial(
                situacao = modelo.situacao,
                abrirLicenca = { modelo.mostrarLicenca = true },
                converter = { modelo.tela = OficinaViewModel.Tela.CONVERTER },
                // Pela tela inicial o Player abre vazio, com a lista de recentes, e nunca o último arquivo.
                player = { modelo.arquivoDoPlayer = null; modelo.tela = OficinaViewModel.Tela.PLAYER },
                estudio = { modelo.tela = OficinaViewModel.Tela.ESTUDIO },
                musica = { modelo.tela = OficinaViewModel.Tela.MUSICA },
                imagem = { modelo.tela = OficinaViewModel.Tela.IMAGEM },
                mesmoVolume = { modelo.igualarAoReceber = true; escolherPasta() },
                transcrever = { modelo.transcreverAoReceber = true; escolher(arrayOf("audio/*", "video/*")) },
                narrar = { modelo.textoParaNarrar = "" },
                figurinhas = { modelo.mostrarFigurinhas = true },
                cloudSync = { modelo.mostrarCloudSync = true },
                modelos = { modelo.mostrarModelos = true },
            )
            return
        }
        OficinaViewModel.Tela.PLAYER -> {
            // O Player fica fora do Surface do app; sem isto o texto simples sairia preto no fundo escuro.
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
                TelaPlayer(
                    uri = modelo.arquivoDoPlayer,
                    selecionar = { modelo.arquivoDoPlayer = it },
                    voltar = { modelo.arquivoDoPlayer = null; modelo.tela = OficinaViewModel.Tela.INICIO },
                    converter = { uri, intervalo -> modelo.adicionarDoPlayer(uri, intervalo) },
                    dublar = { uri -> modelo.arquivoDoPlayer = null; modelo.tela = OficinaViewModel.Tela.INICIO; modelo.adicionarParaDublar(uri) },
                    encaminhar = { envio ->
                        modelo.envioDoPlayer = envio
                        modelo.tela = when (envio.destino) {
                            DestinoDoPlayer.VIDEO -> OficinaViewModel.Tela.ESTUDIO
                            DestinoDoPlayer.IMAGEM -> OficinaViewModel.Tela.IMAGEM
                            DestinoDoPlayer.MUSICA -> OficinaViewModel.Tela.MUSICA
                        }
                    },
                )
            }
            return
        }
        OficinaViewModel.Tela.IMAGEM -> {
            val destino = DestinoDoPlayer.IMAGEM
            EditorDeImagem(voltar = { voltarDoEstudio(destino) },
                ampliadorPago = modelo.situacao.podeConverter && modelo.situacao !is br.com.smellsliketech.converter.licenca.Acesso.Situacao.Teste,
                podeExportar = modelo.situacao.podeConverter, abrirLicenca = { modelo.mostrarLicenca = true },
                projetoInicial = modelo.projetoDeImagemParaAbrir,
                aoConsumirProjetoInicial = { modelo.projetoDeImagemParaAbrir = null },
                envioDoPlayer = modelo.envioDoPlayer?.takeIf { it.destino == destino },
                aoImportarDoPlayer = ::marcarEnvioImportado,
                abrirNoPlayer = { uri, nome -> modelo.retornarExportacaoAoPlayer(uri, nome) })
            return
        }
        OficinaViewModel.Tela.ESTUDIO -> {
            val destino = DestinoDoPlayer.VIDEO
            TelaDoEstudio(
                viewModel(),
                podeExportar = modelo.situacao.podeConverter,
                abrirLicenca = { modelo.mostrarLicenca = true },
                abrirModelos = { modelo.mostrarModelos = true },
                voltar = { voltarDoEstudio(destino) },
                projetoInicial = modelo.projetoDeVideoParaAbrir,
                aoConsumirProjetoInicial = { modelo.projetoDeVideoParaAbrir = null },
                envioDoPlayer = modelo.envioDoPlayer?.takeIf { it.destino == destino },
                aoImportarDoPlayer = ::marcarEnvioImportado,
                abrirNoPlayer = { uri, nome -> modelo.retornarExportacaoAoPlayer(uri, nome) },
            )
            return
        }
        OficinaViewModel.Tela.MUSICA -> {
            val destino = DestinoDoPlayer.MUSICA
            TelaDaMusica(
                viewModel(),
                podeCriar = modelo.situacao.podeConverter,
                abrirLicenca = { modelo.mostrarLicenca = true },
                voltar = { voltarDoEstudio(destino) },
                envioDoPlayer = modelo.envioDoPlayer?.takeIf { it.destino == destino },
                aoImportarDoPlayer = ::marcarEnvioImportado,
                abrirNoPlayer = { uri, nome -> modelo.retornarExportacaoAoPlayer(uri, nome) },
            )
            return
        }
        OficinaViewModel.Tela.CONVERTER -> BackHandler { modelo.tela = OficinaViewModel.Tela.INICIO }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        LazyColumn(
            Modifier.fillMaxSize().safeDrawingPadding(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item { TextButton(onClick = { modelo.tela = OficinaViewModel.Tela.INICIO }) { Text(traduz("← Início")) } }
            item { Cabecalho(modelo.situacao) { modelo.mostrarLicenca = true } }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = escolherArquivos) { Text(traduz("Escolher arquivos")) }
                    OutlinedButton(onClick = escolherPasta, enabled = !modelo.lendoPasta) { Text(traduz(if (modelo.lendoPasta) "Lendo a pasta…" else "Escolher uma pasta")) }
                    OutlinedButton(onClick = { modelo.textoParaNarrar = "" }) { Text(traduz("Narrar um texto")) }
                }
            }
            modelo.aviso?.let { aviso -> item { Aviso(aviso) } }
            val tipos = Tipo.entries.filter { tipo -> modelo.entradas.any { it.tipo == tipo } }
            items(tipos, key = { "tipo-${it.name}" }) { tipo -> CartaoDoTipo(modelo, tipo) }
            if (modelo.entradas.isEmpty() && modelo.trabalhos.isEmpty()) item { Explicacao() }
            if (modelo.trabalhos.isNotEmpty()) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Rotulo(traduz("CONVERSÕES"), Modifier.weight(1f))
                        TextButton(onClick = modelo::limparTerminados) { Text(traduz("Limpar terminadas")) }
                    }
                }
                items(modelo.trabalhos, key = { it.id }) { trabalho ->
                    CartaoDoTrabalho(trabalho, cancelar = { modelo.cancelar(trabalho) }, salvar = { transcricao, formato -> modelo.salvarTranscricao(trabalho, transcricao, formato) })
                }
            }
            item {
                Dica(traduz("* Conversões, OCR e narração Kokoro-82M funcionam sem internet com arquivos salvos no aparelho. As vozes Dora, Alex e Santa já estão no app. Para transcrever, baixe um modelo do Whisper uma vez. Internet é necessária para esse download, instalar/atualizar o app, comprar ou restaurar pela Google Play e abrir páginas externas. Arquivos que estão só na nuvem precisam ser baixados antes. Sua licença já ativada é conferida no aparelho."))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { modelo.mostrarModelos = true }) { Text(traduz("Modelos de transcrição")) }
                    // Abre no navegador a página do site sobre o código aberto do site, do app e do aplicativo para Windows.
                    val contexto = LocalContext.current
                    TextButton(onClick = { abrirNoNavegador(contexto, CODIGO_ABERTO) }) { Text(traduz("Código aberto")) }
                    TextButton(onClick = { abrirNoNavegador(contexto, "https://github.com/mikerock12/smells-like-tech-converter-demo/releases") }) { Text(traduz("Fontes GPL")) }
                }
                Dica(traduz("Copyright © 2026 Smells Like Tech Informática e colaboradores. Código próprio dos clientes integrados sob GPLv3 ou posterior, sem garantia; você pode modificar e redistribuir conforme essa licença. Textos completos e avisos de terceiros estão incluídos no app; os fontes e as receitas estão em Fontes GPL."))
            }
        }
    }
}

@Composable
private fun Cabecalho(situacao: Acesso.Situacao, abrirLicenca: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("SMELLS LIKE TECH", color = MaterialTheme.colorScheme.secondary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(traduz("CONVERTER"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, letterSpacing = 3.sp)
            }
            val (texto, destaque) = when (situacao) {
                is Acesso.Situacao.Unificada, is Acesso.Situacao.Ativa, is Acesso.Situacao.Comprada, is Acesso.Situacao.Assinada -> "Licença ativa" to false
                is Acesso.Situacao.Teste -> (if (situacao.diasRestantes == 1) traduz("Teste: 1 dia") else traduz("Teste: {0} dias", situacao.diasRestantes.toString())) to false
                Acesso.Situacao.TesteAcabou -> "Teste acabou" to true
            }
            OutlinedButton(onClick = abrirLicenca, border = BorderStroke(1.dp, if (destaque) Cores.amarelo else Cores.borda)) {
                Text(traduz(texto), fontSize = 12.sp, color = if (destaque) Cores.amarelo else MaterialTheme.colorScheme.onSurface)
            }
        }
        Text(traduz("Converta no celular, sem enviar nada."), fontSize = 24.sp, fontWeight = FontWeight.SemiBold, lineHeight = 28.sp)
        Text(
            traduz("Imagem, vídeo, áudio, PDF, documentos, transcrição, OCR e narração, tudo no aparelho. Pode converter sem internet.*"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 14.sp,
        )
    }
}

@Composable
private fun Explicacao() {
    Painel {
        Rotulo(traduz("COMO USAR"))
        Text(traduz("Toque em Escolher arquivos, ou compartilhe um arquivo de outro app (galeria, WhatsApp, Arquivos) e escolha Converter: um áudio do WhatsApp vira MP3 ou texto, um .doc vira PDF."), fontSize = 14.sp)
        Text(traduz("Em Escolher uma pasta, entram todos os arquivos dela e das subpastas. O Android não libera a pasta Downloads inteira: escolha uma pasta dentro dela."), fontSize = 14.sp)
        Text(traduz("Os resultados vão para a pasta Downloads/SmellsLikeTech."), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CartaoDoTipo(modelo: OficinaViewModel, tipo: Tipo) {
    val arquivos = modelo.entradas.filter { it.tipo == tipo }
    val ferramenta = modelo.ferramentaDe(tipo)
    val opcoes = modelo.opcoesDe(ferramenta)
    var todos by remember(tipo) { mutableStateOf(false) }
    Painel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Rotulo("${traduz(tipo.rotulo).uppercase()} · ${if (arquivos.size == 1) traduz("1 ARQUIVO") else traduz("{0} ARQUIVOS", arquivos.size.toString())}", Modifier.weight(1f))
            if (arquivos.size > 3) TextButton(onClick = { modelo.removerTodos(tipo) }) { Text(traduz("Remover todos")) }
        }
        val mostrados = if (todos) arquivos.take(200) else arquivos.take(ENTRADAS_NA_TELA)
        mostrados.forEach { entrada ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(entrada.dentro.ifEmpty { entrada.nome }, Modifier.weight(1f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(tamanho(entrada.bytes), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                TextButton(onClick = { modelo.remover(entrada) }) { Text("×") }
            }
        }
        val escondidos = arquivos.size - mostrados.size
        if (escondidos > 0) {
            if (todos) Dica(traduz("E mais {0} arquivos.", escondidos))
            else TextButton(onClick = { todos = true }) { Text(traduz("Mostrar mais {0} arquivos", escondidos), fontSize = 12.sp) }
        }
        Text(traduz("O que fazer"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Ferramenta.para(tipo, arquivos.map { it.extensao }).forEach { opcao ->
                FilterChip(selected = opcao == ferramenta, onClick = { modelo.ferramentaDoTipo[tipo] = opcao }, label = { Text(traduz(opcao.titulo), fontSize = 12.sp) })
            }
        }
        Ajustes(modelo, ferramenta, opcoes, arquivos.firstOrNull()) { modelo.opcoesDaFerramenta[ferramenta] = it }
        arquivos.firstOrNull { it.pasta.isNotEmpty() }?.let { primeiro ->
            if (!ferramenta.juntaTudo && !ferramenta.transcreve) Dica(traduz("O resultado vai para Downloads/SmellsLikeTech/{0}, com as mesmas subpastas.", primeiro.lugarNaSaida(ferramenta).substringBefore('/')))
        }
        val dubla = ferramenta == Ferramenta.VIDEO_DUBLAR || ferramenta == Ferramenta.AUDIO_DUBLAR
        Button(onClick = { modelo.converter(tipo) }, enabled = !dubla || podeDublar(opcoes.dublagem), modifier = Modifier.fillMaxWidth()) {
            Text(if (arquivos.size == 1 || ferramenta.juntaTudo) traduz(ferramenta.titulo) else "${traduz(ferramenta.titulo)} (${arquivos.size})")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Escolha(titulo: String, valores: List<T>, atual: T, rotulo: (T) -> String, escolher: (T) -> Unit) {
    Text(traduz(titulo), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        valores.forEach { valor -> FilterChip(selected = valor == atual, onClick = { escolher(valor) }, label = { Text(traduzNumerada(rotulo(valor)), fontSize = 12.sp) }) }
    }
}

@Composable
private fun Chave(titulo: String, ligada: Boolean, mudar: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(traduz(titulo), fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = ligada, onCheckedChange = mudar)
    }
}

private fun maiusculo(formato: String) = formato.uppercase()
private fun comOriginal(valor: Int, sufixo: String) = if (valor == 0) "Original" else "$valor$sufixo"
private fun decimal(valor: Number) = valor.toString().removeSuffix(".0").replace('.', ',')

/**
 * Os ajustes de cada ferramenta, os mesmos do aplicativo para Windows. Os valores vêm das
 * listas permitidas (Listas), e o motor confere de novo antes de montar o comando.
 */
@Composable
private fun Ajustes(modelo: OficinaViewModel, ferramenta: Ferramenta, opcoes: Opcoes, amostra: Entrada?, mudar: (Opcoes) -> Unit) {
    var mais by remember(ferramenta) { mutableStateOf(false) }
    if (ferramenta.formatos.size > 1) {
        Escolha("Formato", ferramenta.formatos, opcoes.formato, { if (it == "original") traduz("O de cada música") else maiusculo(it) }) { mudar(opcoes.copy(formato = it)) }
    }
    val perdeQualidade = opcoes.formato in listOf("jpg", "webp", "avif")
    when (ferramenta) {
        Ferramenta.IMAGEM_CONVERTER, Ferramenta.IMAGEM_COMPRIMIR, Ferramenta.IMAGEM_REDIMENSIONAR -> {
            if (perdeQualidade) Escolha("Qualidade", listOf(95, 85, 75, 60, 45, 30), opcoes.qualidade, { "$it%" }) { mudar(opcoes.copy(qualidade = it)) }
            if (opcoes.formato == "jxl") {
                // JPEG XL: os perfis do plano, o JPEG reversível, o esforço e 8 ou 16 bits (RGBA_F16, que guarda HDR).
                val perfis = PerfisJxl.TODOS.map { it.id } + PerfisJxl.JPEG_REVERSIVEL
                Escolha("Perfil do JPEG XL", perfis, opcoes.perfilJxl, { id ->
                    if (id == PerfisJxl.JPEG_REVERSIVEL) "JPEG reversível" else PerfisJxl.TODOS.first { it.id == id }.rotulo
                }) { mudar(opcoes.copy(perfilJxl = it)) }
                if (opcoes.perfilJxl == PerfisJxl.JPEG_REVERSIVEL) Dica(traduz("Só com JPEG na entrada e sem mudar tamanho, proporção ou giro: o JPEG entra inteiro no JXL e volta byte a byte ao converter para JPG."))
                else {
                    if (opcoes.perfilJxl == "qualidade") Escolha("Qualidade", listOf(95, 90, 85, 75, 60, 45, 30), opcoes.qualidade, { "$it%" }) { mudar(opcoes.copy(qualidade = it)) }
                    Escolha("Esforço", listOf(3, 5, 7, 9), opcoes.esforcoJxl, { "$it" }) { mudar(opcoes.copy(esforcoJxl = it)) }
                    Escolha("Profundidade de cor", listOf(8, 16), opcoes.profundidadeJxl, { if (it == 16) "16 bits (alta fidelidade)" else "8 bits" }) { mudar(opcoes.copy(profundidadeJxl = it)) }
                }
            }
            if (opcoes.formato == "jpg" && ferramenta == Ferramenta.IMAGEM_CONVERTER) {
                Chave("JXL feito de JPEG: devolver o JPEG original", opcoes.reconstruirJpeg) { mudar(opcoes.copy(reconstruirJpeg = it)) }
            }
            Escolha("Largura máxima", listOf(0, 3840, 2560, 1920, 1280, 1080, 800, 640, 320), opcoes.larguraMaxima, { comOriginal(it, " px") }) { mudar(opcoes.copy(larguraMaxima = it)) }
            if (opcoes.formato == "ico") Dica(traduz("O ícone sai quadrado, com os tamanhos de 16 a 256 px."))
        }
        Ferramenta.IMAGEM_RECORTAR -> {
            Escolha("Proporção", Proporcao.entries.drop(1), opcoes.proporcao, { it.rotulo }) { mudar(opcoes.copy(proporcao = it)) }
            Escolha("Como encaixar", Encaixe.entries, opcoes.encaixe, { it.rotulo }) { mudar(opcoes.copy(encaixe = it)) }
            if (perdeQualidade) Escolha("Qualidade", listOf(95, 85, 75, 60), opcoes.qualidade, { "$it%" }) { mudar(opcoes.copy(qualidade = it)) }
        }
        Ferramenta.IMAGEM_GIRAR -> {
            Escolha("Girar", listOf(0, 90, 180, 270), opcoes.graus, { "$it°" }) { mudar(opcoes.copy(graus = it)) }
            Chave("Espelhar na horizontal", opcoes.espelharHorizontal) { mudar(opcoes.copy(espelharHorizontal = it)) }
            Chave("Espelhar na vertical", opcoes.espelharVertical) { mudar(opcoes.copy(espelharVertical = it)) }
        }
        Ferramenta.IMAGEM_ICONE -> Dica(traduz("Sai um .ico quadrado com os tamanhos de 16 a 256 px (o que sobra fica transparente)."))

        Ferramenta.VIDEO_CONVERTER, Ferramenta.VIDEO_COMPRIMIR, Ferramenta.GIF_PARA_VIDEO -> {
            if (ferramenta == Ferramenta.GIF_PARA_VIDEO) Escolha("Repetições do GIF", listOf(1, 2, 3, 5, 10, 20), opcoes.repeticoesDoGif, { "$it" }) { mudar(opcoes.copy(repeticoesDoGif = it)) }
            Escolha("Resolução", listOf(0) + Listas.ALTURAS, opcoes.alturaDoVideo, { comOriginal(it, "p") }) { mudar(opcoes.copy(alturaDoVideo = it)) }
            Escolha("Qualidade", listOf(20, 40, 65, 80, 95), opcoes.qualidadeDoVideo, {
                when (it) { 20 -> "Mínima"; 40 -> "Arquivo menor"; 65 -> "Boa"; 80 -> "Alta"; else -> "Máxima" }
            }) { mudar(opcoes.copy(qualidadeDoVideo = it)) }
            if (ferramenta == Ferramenta.VIDEO_CONVERTER) {
                Chave("Mais ajustes (FPS, velocidade, proporção, girar)", mais) { mais = it }
                if (mais) {
                    Escolha("Quadros por segundo", listOf(0) + Listas.FPS, opcoes.quadrosPorSegundo, { comOriginal(it, "") }) { mudar(opcoes.copy(quadrosPorSegundo = it)) }
                    Escolha("Velocidade", Listas.VELOCIDADES, opcoes.velocidade, { "${decimal(it)}x" }) { mudar(opcoes.copy(velocidade = it)) }
                    Escolha("Proporção", Proporcao.entries, opcoes.proporcao, { it.rotulo }) { mudar(opcoes.copy(proporcao = it)) }
                    if (opcoes.proporcao != Proporcao.ORIGINAL) Escolha("Como encaixar", Encaixe.entries, opcoes.encaixe, { it.rotulo }) { mudar(opcoes.copy(encaixe = it)) }
                    Escolha("Girar", listOf(0, 90, 180, 270), opcoes.graus, { "$it°" }) { mudar(opcoes.copy(graus = it)) }
                    Chave("Tirar o áudio", opcoes.removerAudio) { mudar(opcoes.copy(removerAudio = it)) }
                }
            }
        }
        Ferramenta.VIDEO_CORTAR -> Trecho(amostra, opcoes, mudar)
        Ferramenta.AUDIO_CORTAR, Ferramenta.AUDIO_EDITAR -> {
            Trecho(amostra, opcoes, mudar)
            AjustesDeAudio(opcoes, mudar)
            Escolha("Volume", listOf(0.0, 0.5, 1.0, 1.5, 2.0, 3.0, 4.0), opcoes.volume, { "${(it * 100).toInt()}%" }) { mudar(opcoes.copy(volume = it)) }
            Escolha("Velocidade", Listas.VELOCIDADES, opcoes.velocidade, { "${decimal(it)}x" }) { mudar(opcoes.copy(velocidade = it)) }
            Escolha("Fade de entrada", listOf(0.0, 1.0, 2.0, 3.0, 5.0, 10.0), opcoes.fadeEntrada, { "${decimal(it)} s" }) { mudar(opcoes.copy(fadeEntrada = it)) }
            Escolha("Fade de saída", listOf(0.0, 1.0, 2.0, 3.0, 5.0, 10.0), opcoes.fadeSaida, { "${decimal(it)} s" }) { mudar(opcoes.copy(fadeSaida = it)) }
        }
        Ferramenta.VIDEO_PARA_AUDIO, Ferramenta.AUDIO_CONVERTER -> {
            AjustesDeAudio(opcoes, mudar)
            Chave("Cortar um trecho", mais) { mais = it }
            if (mais) Trecho(amostra, opcoes, mudar)
        }
        Ferramenta.VIDEO_GIF -> {
            Escolha("Quadros por segundo", Listas.FPS_DO_GIF, opcoes.fpsDoGif, { "$it" }) { mudar(opcoes.copy(fpsDoGif = it)) }
            Escolha("Largura", Listas.LARGURAS_DO_GIF, opcoes.larguraDoGif, { "$it px" }) { mudar(opcoes.copy(larguraDoGif = it)) }
            Escolha("Repetições", Repeticoes.TODAS, opcoes.vezesDoGif, Repeticoes::rotulo) { mudar(opcoes.copy(vezesDoGif = it)) }
            Dica(traduz("Sem corte, o GIF usa os 10 primeiros segundos (no máximo 2 minutos)."))
            Trecho(amostra, opcoes, mudar)
        }
        Ferramenta.VIDEO_QUADROS -> {
            Escolha("Imagens por segundo de vídeo", Listas.TAXAS_DE_QUADROS, opcoes.quadrosExtraidosPorSegundo, ::decimal) { mudar(opcoes.copy(quadrosExtraidosPorSegundo = it)) }
            Escolha("No máximo", listOf(30, 100, 300, 1000), opcoes.maximoDeQuadros, { "$it imagens" }) { mudar(opcoes.copy(maximoDeQuadros = it)) }
            Trecho(amostra, opcoes, mudar)
        }
        Ferramenta.VIDEO_TRANSCREVER, Ferramenta.AUDIO_TRANSCREVER -> {
            val instalados = modelo.modelosInstalados()
            if (instalados.isEmpty()) {
                Text(traduz("Nenhum modelo do Whisper no celular ainda."), color = Cores.amarelo, fontSize = 13.sp)
            } else {
                Escolha("Qualidade da transcrição", instalados.map { it.id }, opcoes.modelo, { id -> ModeloWhisper.de(id)?.let { traduz(it.rotulo) } ?: id }) { mudar(opcoes.copy(modelo = it)) }
                ModeloWhisper.de(opcoes.modelo)?.let { Text("${traduz(it.porque)} · ${traduz("motor {0}", it.tecnico)}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            OutlinedButton(onClick = { modelo.mostrarModelos = true }) { Text(if (instalados.isEmpty()) traduz("Baixar um modelo") else traduz("Modelos de transcrição")) }
            Escolha("Idioma", Listas.IDIOMAS.keys.toList(), opcoes.idioma, { Listas.IDIOMAS[it] ?: it }) { mudar(opcoes.copy(idioma = it)) }
            Chave("Transcrever só um trecho", mais) { mais = it }
            if (mais) Trecho(amostra, opcoes, mudar)
        }

        Ferramenta.PDF_DIVIDIR -> {
            Escolha("Como dividir", ModoDeDividir.entries, opcoes.modoDeDividir, { it.rotulo }) { mudar(opcoes.copy(modoDeDividir = it)) }
            when (opcoes.modoDeDividir) {
                ModoDeDividir.PAGINAS -> CampoDeTexto("Páginas (ex.: 1-3, 5, 8-)", opcoes.paginas) { mudar(opcoes.copy(paginas = it)) }
                ModoDeDividir.BLOCOS -> Escolha("Páginas por arquivo", listOf(2, 5, 10, 20, 50), opcoes.paginasPorBloco, { "$it" }) { mudar(opcoes.copy(paginasPorBloco = it)) }
                ModoDeDividir.CADA_PAGINA -> Unit
            }
        }
        Ferramenta.PDF_GIRAR -> Escolha("Girar", listOf(90, 180, 270), opcoes.graus, { "$it°" }) { mudar(opcoes.copy(graus = it)) }
        Ferramenta.PDF_COMPRIMIR -> {
            Escolha("Compressão", CompressaoPdf.entries, opcoes.compressaoPdf, { it.rotulo }) { mudar(opcoes.copy(compressaoPdf = it)) }
            Dica(traduz("Reduz fotos sem transformar o texto em imagem. PDFs já compactos podem não diminuir; nunca aumenta o arquivo. Imagens com transparência, assinaturas e proteção recebem tratamento conservador."))
        }
        Ferramenta.PDF_PARA_IMAGENS -> Escolha("Resolução", Listas.DPIS, opcoes.dpi, { "$it dpi" }) { mudar(opcoes.copy(dpi = it)) }
        Ferramenta.PDF_PARA_DOCUMENTO -> Dica(traduz("Páginas escaneadas passam pelo OCR (reconhecimento de texto)."))
        Ferramenta.LEGENDA_CONVERTER -> {
            Escolha("Atraso (negativo adianta)", listOf(-10.0, -5.0, -2.0, -1.0, -0.5, 0.0, 0.5, 1.0, 2.0, 5.0, 10.0), opcoes.atrasoLegendaSegundos, { "${decimal(it)} s" }) { mudar(opcoes.copy(atrasoLegendaSegundos = it)) }
        }

        Ferramenta.TEXTO_NARRAR, Ferramenta.LEGENDA_NARRAR, Ferramenta.PDF_NARRAR, Ferramenta.DOCUMENTO_NARRAR, Ferramenta.IMAGEM_NARRAR -> {
            if (ferramenta == Ferramenta.PDF_NARRAR || ferramenta == Ferramenta.IMAGEM_NARRAR) Dica(traduz("Páginas escaneadas e fotos passam pelo reconhecimento de texto antes da leitura."))
            AjustesDaFala(opcoes, mudar)
        }
        Ferramenta.AUDIO_SEPARAR_FAIXAS, Ferramenta.VIDEO_VOZ -> AjustesDasFaixas(ferramenta == Ferramenta.VIDEO_VOZ, opcoes, mudar)
        Ferramenta.AUDIO_MESMO_VOLUME -> {
            Escolha("Volume final", VolumeIgual.ALVOS.keys.toList(), opcoes.alvoDeVolume, { traduz(VolumeIgual.ALVOS.getValue(it)) }) { mudar(opcoes.copy(alvoDeVolume = it)) }
            Dica(traduz("Cada música é medida e recebe um ajuste só, do começo ao fim: as partes calmas e fortes continuam como eram. Título, artista e capa são mantidos. As originais não mudam."))
        }
        Ferramenta.AUDIO_RESTAURAR -> AjustesDoRestaurador(opcoes, mudar)
        Ferramenta.VIDEO_DUBLAR, Ferramenta.AUDIO_DUBLAR -> AjustesDaDublagem(amostra?.uri, opcoes.dublagem, soAudio = ferramenta == Ferramenta.AUDIO_DUBLAR) { mudar(opcoes.copy(dublagem = it)) }
        else -> Unit
    }
}

@Composable
internal fun Dica(texto: String) {
    Text(traduz(texto), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
}

@Composable
private fun AjustesDeAudio(opcoes: Opcoes, mudar: (Opcoes) -> Unit) {
    if (!Listas.semPerda(opcoes.formato)) {
        Escolha("Bitrate", listOf(0) + Listas.BITRATES, opcoes.bitrate, { if (it == 0) "Padrão" else "$it kbps" }) { mudar(opcoes.copy(bitrate = it)) }
    }
    val taxas = if (opcoes.formato == "opus") Listas.TAXAS.filter { it in Listas.TAXAS_DO_OPUS } else Listas.TAXAS
    Escolha("Taxa de amostragem", listOf(0) + taxas, opcoes.taxaDeAmostragem.takeIf { it == 0 || it in taxas } ?: 0, {
        if (it == 0) "Original" else "${decimal(it / 1000.0)} kHz"
    }) { mudar(opcoes.copy(taxaDeAmostragem = it)) }
    Escolha("Canais", listOf(0, 2, 1), opcoes.canais, { when (it) { 0 -> "Original"; 1 -> "Mono"; else -> "Estéreo" } }) { mudar(opcoes.copy(canais = it)) }
    Chave("Normalizar o volume", opcoes.normalizar) { mudar(opcoes.copy(normalizar = it)) }
}

/** Abaixo disso (≈3,5 GB de RAM, comum em celulares com Android 9) a narração avisa do risco. */
private const val MEMORIA_CONFORTAVEL_PARA_NARRAR = 3_500L * 1024 * 1024

@Composable
private fun AjustesDaFala(opcoes: Opcoes, mudar: (Opcoes) -> Unit) {
    val contexto = LocalContext.current
    val poucaMemoria = remember {
        val memoria = android.app.ActivityManager.MemoryInfo()
        contexto.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(memoria)
        memoria.totalMem in 1 until MEMORIA_CONFORTAVEL_PARA_NARRAR
    }
    // O modelo Kokoro fp32 ocupa ~320 MB carregado; com pouca RAM o Android pode encerrar o app.
    if (poucaMemoria) Dica(traduz("Este celular tem pouca memória para a voz Kokoro: a narração pode demorar bastante ou ser interrompida. Feche outros apps antes e prefira textos mais curtos."))
    Escolha("Voz", listOf("pf_dora", "pm_alex", "pm_santa"), opcoes.vozDaNarracao, {
        when (it) { "pf_dora" -> "Dora"; "pm_alex" -> "Alex"; else -> "Santa" }
    }) { mudar(opcoes.copy(vozDaNarracao = it)) }
    Text(traduz("Motor Kokoro-82M, no seu aparelho."), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Escolha("Velocidade da fala", listOf(0.75f, 1f, 1.25f, 1.5f), opcoes.velocidadeDaFala, { "${decimal(it)}x" }) { mudar(opcoes.copy(velocidadeDaFala = it)) }
    if (!Listas.semPerda(opcoes.formato)) {
        Escolha("Bitrate", listOf(0, 64, 128, 192), opcoes.bitrate, { if (it == 0) "Padrão" else "$it kbps" }) { mudar(opcoes.copy(bitrate = it)) }
    }
}

@Composable
private fun Trecho(amostra: Entrada?, opcoes: Opcoes, mudar: (Opcoes) -> Unit) {
    // Com o arquivo à mão, o mini player marca o trecho; os campos continuam valendo.
    if (amostra != null && amostra.tipo in setOf(Tipo.VIDEO, Tipo.AUDIO)) {
        PreviaDoTrecho(amostra.uri, amostra.tipo == Tipo.VIDEO, opcoes, mudar = mudar)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CampoDeTempo("Início", opcoes.inicioSegundos, Modifier.weight(1f)) { mudar(opcoes.copy(inicioSegundos = it)) }
        CampoDeTempo("Fim", opcoes.fimSegundos, Modifier.weight(1f)) { mudar(opcoes.copy(fimSegundos = it)) }
    }
}

@Composable
private fun CampoDeTexto(rotulo: String, valor: String, mudar: (String) -> Unit) {
    OutlinedTextField(value = valor, onValueChange = mudar, label = { Text(traduz(rotulo)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
}

/**
 * Tempo em "m:ss" ou em segundos. O teclado numérico não tem ":", então "1-05" e "1.05" também
 * valem (veja Relogio). Quando o mini player marca um tempo, o campo acompanha.
 */
@Composable
private fun CampoDeTempo(rotulo: String, segundos: Double, modifier: Modifier, mudar: (Double) -> Unit) {
    var texto by remember { mutableStateOf(if (segundos > 0) Relogio.escrever(segundos) else "") }
    LaunchedEffect(segundos) {
        val digitado = Relogio.ler(texto) ?: 0.0
        if (Relogio.milesimo(digitado) != Relogio.milesimo(segundos)) texto = if (segundos > 0) Relogio.escrever(segundos) else ""
    }
    OutlinedTextField(
        value = texto,
        onValueChange = { novo ->
            texto = novo
            if (novo.isBlank()) mudar(0.0) else Relogio.ler(novo)?.let(mudar)
        },
        label = { Text("${traduz(rotulo)} (m:ss)") },
        isError = texto.isNotBlank() && Relogio.ler(texto) == null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}

/** Resultados mostrados por conversão; o resto fica só na pasta (um vídeo pode virar 300 quadros). */
private const val RESULTADOS_NA_TELA = 12
/** Arquivos de uma pasta mostrados antes de "Mostrar mais". */
private const val ENTRADAS_NA_TELA = 12

@Composable
private fun CartaoDoTrabalho(trabalho: br.com.smellsliketech.converter.conversao.Trabalho, cancelar: () -> Unit, salvar: (Transcricao, String) -> Unit) {
    val contexto = LocalContext.current
    Painel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(traduz(trabalho.titulo), fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (!trabalho.terminado) TextButton(onClick = cancelar) { Text(traduz("Cancelar")) }
        }
        Text(trabalho.arquivos.take(20).joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!trabalho.terminado) {
            if (trabalho.progresso <= 0) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(progress = { trabalho.progresso / 100f }, modifier = Modifier.fillMaxWidth())
            Text(textoDoAndamento(trabalho.progresso, trabalho.restante), fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(trabalho.textoDaEtapa(), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            AvisoDeBateria()
        }
        trabalho.erro?.let { Aviso(it) }
        if (trabalho.falhas.isNotEmpty()) {
            Aviso(traduz(if (trabalho.falhas.size == 1) "{0} arquivo não pôde ser convertido. Os outros seguiram." else "{0} arquivos não puderam ser convertidos. Os outros seguiram.", trabalho.falhas.size))
            trabalho.falhas.take(5).forEach { (nome, motivo) -> Dica("$nome: ${traduz(motivo)}") }
        }
        trabalho.transcricoes.forEach { transcricao ->
            CaixaDaTranscricao(transcricao, mostrarNome = trabalho.transcricoes.size > 1, salvando = trabalho.salvando) { formato -> salvar(transcricao, formato) }
        }
        trabalho.resultados.take(RESULTADOS_NA_TELA).forEach { resultado ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    NomeDoArquivo(resultado.nome)
                    Text(tamanho(resultado.bytes), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    resultado.nota?.let { Text(traduzNumerada(it), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp) }
                }
                TextButton(onClick = { abrir(contexto, resultado) }) { Text(traduz("Abrir")) }
            }
            BarraDeCompartilhar(resultado)
        }
        val resto = trabalho.resultados.size - RESULTADOS_NA_TELA
        if (resto > 0) Text(traduz(if (resto == 1) "E mais {0} arquivo." else "E mais {0} arquivos.", resto), fontSize = 13.sp)
        if (trabalho.resultados.isNotEmpty() && trabalho.erro == null) {
            Text(traduz("Salvo em Downloads/SmellsLikeTech."), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        }
    }
}

/** Formatos de "Salvar como" e o rótulo de cada um. */
private val ROTULOS_DE_SALVAR = mapOf("txt" to "TXT", "pdf" to "PDF", "docx" to "Word (.docx)", "srt" to "Legenda SRT", "vtt" to "Legenda VTT", "md" to "Markdown")

/** O texto transcrito numa caixa, para ler e copiar, e os formatos para salvar. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CaixaDaTranscricao(transcricao: Transcricao, mostrarNome: Boolean, salvando: Boolean, salvar: (String) -> Unit) {
    val contexto = LocalContext.current
    val escopo = rememberCoroutineScope()
    var copiado by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (mostrarNome) Text(transcricao.nomeOriginal, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.background,
            border = BorderStroke(1.dp, Cores.borda),
            modifier = Modifier.fillMaxWidth(),
        ) {
            SelectionContainer(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(12.dp)) {
                Text(traduz(transcricao.texto), fontSize = 15.sp, lineHeight = 22.sp)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = {
                val area = contexto.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                area.setPrimaryClip(ClipData.newPlainText("Transcrição", transcricao.texto))
                copiado = true
                escopo.launch { delay(2_000); copiado = false }
            }) { Text(if (copiado) traduz("Copiado") else traduz("Copiar o texto")) }
            Text(traduz("{0} palavras", (transcricao.palavras).toString()), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        }
        Text(traduz("Salvar como"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Transcricao.FORMATOS.forEach { formato ->
                OutlinedButton(onClick = { salvar(formato) }, enabled = !salvando) { Text(ROTULOS_DE_SALVAR[formato] ?: formato.uppercase(), fontSize = 13.sp) }
            }
        }
    }
}

/**
 * A licença. As duas variantes mudam só aqui: a do site manda comprar no site; a da Google
 * Play vende pelo Google Play e não pode apontar para outro jeito de pagar (regra da loja),
 * então nela o texto não fala do site. A chave de quem já comprou vale nas duas.
 */
@Composable
private fun TelaDaLicenca(modelo: OficinaViewModel, fechar: () -> Unit) {
    val contexto = LocalContext.current
    val atividade = contexto.atividade()
    val pelaPlay = BuildConfig.PELA_PLAY
    val escopo = rememberCoroutineScope()
    var chave by remember { mutableStateOf("") }
    var mensagem by remember { mutableStateOf<String?>(null) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        LazyColumn(Modifier.fillMaxSize().safeDrawingPadding(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(traduz("Licença"), fontSize = 24.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = fechar) { Text(traduz("Voltar")) }
                }
            }
            item {
                Painel {
                    when (val situacao = modelo.situacao) {
                        is Acesso.Situacao.Unificada -> {
                            Rotulo(traduz("LICENÇA ATIVA"))
                            Text(situacao.ate?.let { traduz("vale até {0}", it.toString().take(10)) } ?: traduz("não vence"))
                        }
                        is Acesso.Situacao.Ativa -> {
                            Rotulo(traduz("LICENÇA ATIVA"))
                            Text("${nomeDoPlano(situacao.carga.plano)} · ${situacao.carga.email}", fontWeight = FontWeight.SemiBold)
                            Text(traduz("Pedido {0} · {1}", (situacao.carga.id).toString(), (if (situacao.carga.expira == null) traduz("não vence") else traduz("vale até {0}", situacao.carga.expira.take(10)))), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                            OutlinedButton(onClick = modelo::removerLicenca) { Text(traduz("Remover deste celular")) }
                        }
                        is Acesso.Situacao.Comprada -> {
                            Rotulo(traduz("COMPRADO NA GOOGLE PLAY"))
                            Text(traduz("Aplicativo para Android · vitalício"), fontWeight = FontWeight.SemiBold)
                            Text(traduz("Pedido {0} · não vence", (situacao.recibo.pedido).toString()), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                        }
                        is Acesso.Situacao.Assinada -> {
                            Rotulo(traduz("ASSINATURA MENSAL NA GOOGLE PLAY"))
                            Text(traduz("Aplicativo para Android · mensal"), fontWeight = FontWeight.SemiBold)
                            Text(traduz("Pedido {0} · renova todo mês pela Google Play. Cancele quando quiser.", (situacao.recibo.pedido).toString()), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                            OutlinedButton(onClick = {
                                runCatching {
                                    contexto.startActivity(Intent(Intent.ACTION_VIEW,
                                        Uri.parse("https://play.google.com/store/account/subscriptions?sku=${ReciboDaPlay.PRODUTO_MENSAL}&package=${contexto.packageName}")))
                                }
                            }) { Text(traduz("Gerenciar ou cancelar na Google Play")) }
                            Text(traduz("Quer parar de pagar todo mês? A licença vitalícia libera o app para sempre."), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                        }
                        is Acesso.Situacao.Teste -> {
                            Rotulo(traduz("TESTE GRÁTIS"))
                            Text(if (situacao.diasRestantes == 1) traduz("Falta 1 dia de teste completo.") else traduz("Faltam {0} dias de teste completo.", situacao.diasRestantes.toString()), fontWeight = FontWeight.SemiBold)
                            Text(traduz("31 ou 366 dias, sem renovação automática, ou licença vitalícia."), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                        }
                        Acesso.Situacao.TesteAcabou -> {
                            Rotulo(traduz("O TESTE ACABOU"))
                            Text(traduz("31 ou 366 dias, sem renovação automática, ou licença vitalícia."), fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (modelo.situacao !is Acesso.Situacao.Ativa) modelo.recusaDaChave?.let {
                        Text(traduzNumerada(it), color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                    }
                    val emailAtual = modelo.emailDaConta
                    if (emailAtual == null) {
                        var email by remember { mutableStateOf("") }
                        var codigo by remember { mutableStateOf("") }
                        OutlinedTextField(email, { email = it }, label = { Text(traduz("E-mail da compra")) }, singleLine = true)
                        TextButton({ modelo.entrarNaConta(email, null) }, enabled = !modelo.ocupada && '@' in email) { Text(traduz("Enviar código")) }
                        OutlinedTextField(codigo, { codigo = it.filter(Char::isDigit).take(6) }, label = { Text(traduz("Código de 6 números")) }, singleLine = true)
                        Button({ modelo.entrarNaConta(email, codigo) }, enabled = !modelo.ocupada && codigo.length == 6) { Text(traduz("Entrar")) }
                    } else {
                        Text(emailAtual)
                        TextButton(modelo::sairDaConta) { Text(traduz("Sair")) }
                    }
                    val podeComprar = atividade != null && (!pelaPlay || emailAtual != null)
                    val ativa = (modelo.situacao as? Acesso.Situacao.Unificada)?.let { it.ate == null } == true || modelo.situacao is Acesso.Situacao.Ativa || modelo.situacao is Acesso.Situacao.Comprada
                    val assinada = modelo.situacao is Acesso.Situacao.Assinada
                    if (!ativa && !assinada) {
                        Dica(traduz("Windows e Android. Site e plugin Pro por 366 dias no vitalício ou pelo prazo do plano."))
                        Button(onClick = { atividade?.let { modelo.comprar(it, mensal = true) } }, enabled = podeComprar) {
                            Text(traduz("31 dias") + (modelo.precoMensalDaLoja?.let { " · $it" } ?: ""))
                        }
                        OutlinedButton(onClick = { atividade?.let(modelo::comprarAnual) }, enabled = podeComprar) {
                            Text(traduz("366 dias") + (modelo.precoAnualDaLoja?.let { " · $it" } ?: ""))
                        }
                    }
                    if (!ativa) {
                        OutlinedButton(onClick = { atividade?.let { modelo.comprar(it) } }, enabled = podeComprar) {
                            Text(modelo.precoDaLoja?.let { traduz("Licença vitalícia · {0}, uma vez", it) } ?: traduz("Licença vitalícia, uma vez"))
                        }
                    }
                    if (pelaPlay && modelo.situacao !is Acesso.Situacao.Comprada) {
                        TextButton(onClick = modelo::restaurar) { Text(traduz("Já comprei: restaurar a compra")) }
                    }
                    modelo.recadoDaLoja?.let { Aviso(it) }
                }
            }
            item {
                Painel {
                    Rotulo(traduz("ATIVAR UMA CHAVE"))
                    Text(
                        if (pelaPlay) traduz("Tem uma chave de licença (SLT1…)? Cole aqui. Ela é conferida no celular, sem internet.")
                        else traduz("Cole a chave que chegou no e-mail da compra (ou em Minha conta, no site). Ela é conferida aqui, sem internet."),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                    )
                    OutlinedTextField(
                        value = chave,
                        onValueChange = { chave = it },
                        placeholder = { Text(traduz("SLT1.…")) },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth().height(120.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = {
                            val area = contexto.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            area.primaryClip?.getItemAt(0)?.coerceToText(contexto)?.toString()?.let { chave = it }
                        }) { Text(traduz("Colar")) }
                        Button(onClick = {
                            escopo.launch {
                                mensagem = when (val resultado = modelo.ativar(chave)) {
                                    is Acesso.Ativacao.Ativada -> "Pronto: ${nomeDoPlano(resultado.carga.plano)} ativado neste celular.".also { chave = "" }
                                    is Acesso.Ativacao.Recusada -> resultado.motivo
                                }
                            }
                        }, enabled = chave.isNotBlank()) { Text(traduz("Ativar")) }
                    }
                    mensagem?.let { Aviso(it) }
                }
            }
            item {
                Text(
                    traduz("31 ou 366 dias, sem renovação automática, ou licença vitalícia."),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
            // A Google Play exige o link da política dentro do app. Abre no navegador.
            item {
                TextButton(onClick = { runCatching { contexto.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(POLITICA_DE_PRIVACIDADE))) } }) {
                    Text(traduz("Política de privacidade"))
                }
            }
        }
    }
}

@Composable
private fun DialogoDeNarracao(modelo: OficinaViewModel, inicial: String, aoFechar: () -> Unit) {
    var texto by remember { mutableStateOf(inicial) }
    val opcoes = modelo.opcoesDaNarracao
    AlertDialog(
        onDismissRequest = aoFechar,
        title = { Text(traduz("Narrar um texto")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(traduz("Kokoro-82M em português, inteiramente no celular e sem internet."), fontSize = 13.sp)
                OutlinedTextField(value = texto, onValueChange = { texto = it }, modifier = Modifier.fillMaxWidth().height(160.dp))
                Escolha("Formato", Ferramenta.TEXTO_NARRAR.formatos, opcoes.formato, ::maiusculo) { modelo.opcoesDaNarracao = opcoes.copy(formato = it) }
                AjustesDaFala(opcoes) { modelo.opcoesDaNarracao = it }
            }
        },
        confirmButton = { Button(onClick = { modelo.narrar(texto) }, enabled = texto.isNotBlank()) { Text(traduz("Narrar")) } },
        dismissButton = { TextButton(onClick = aoFechar) { Text(traduz("Cancelar")) } },
    )
}

/** Os modelos do Whisper: baixar uma vez (da internet), depois transcrever sem internet. */
@Composable
private fun TelaDosModelos(modelo: OficinaViewModel, fechar: () -> Unit) {
    val contexto = LocalContext.current
    LaunchedEffect(Unit) {
        while (true) {
            modelo.atualizarModelos()
            delay(1_000)
        }
    }
    val livre = remember(modelo.estadoDosModelos.values.toList()) {
        runCatching { StatFs((contexto.getExternalFilesDir(null) ?: contexto.filesDir).path).availableBytes }.getOrDefault(0L)
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        LazyColumn(Modifier.fillMaxSize().safeDrawingPadding(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(traduz("Modelos de transcrição"), fontSize = 24.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = fechar) { Text(traduz("Voltar")) }
                }
            }
            item {
                Text(
                    traduz("A transcrição usa o Whisper, no próprio celular. Cada modelo é baixado uma vez, do repositório oficial do whisper.cpp; depois tudo funciona sem internet, e o áudio nunca sai do aparelho. Prefira o Wi-Fi: os arquivos são grandes."),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
            }
            if (livre > 0) item { Dica(traduz("Espaço livre no celular: {0}", (tamanho(livre)).toString())) }
            items(ModeloWhisper.entries, key = { it.id }) { item ->
                val estado = modelo.estadoDosModelos[item] ?: ModelosWhisper.Estado.Ausente
                val cabe = livre == 0L || livre > item.bytes + 50_000_000
                Painel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(traduz(item.rotulo), fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text(tamanho(item.bytes), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    }
                    Text(traduz(item.porque), fontSize = 13.sp)
                    Text(traduz("motor {0}", item.tecnico), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    when (estado) {
                        ModelosWhisper.Estado.Ausente -> Button(onClick = { modelo.baixarModelo(item) }, enabled = cabe) { Text(if (cabe) traduz("Baixar") else traduz("Falta espaço")) }
                        is ModelosWhisper.Estado.Baixando -> {
                            if (estado.bytes <= 0) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            else LinearProgressIndicator(progress = { estado.bytes.toFloat() / estado.total.coerceAtLeast(1) }, modifier = Modifier.fillMaxWidth())
                            val andamento = remember(item) { Andamento() }
                            val porcentagem = (estado.bytes * 100 / estado.total.coerceAtLeast(1)).toInt()
                            val restante = remember(estado.bytes) { andamento.registrar(porcentagem) }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(traduz("Baixando: {0} de {1}", (tamanho(estado.bytes).ifEmpty { "0 MB" }).toString(), (tamanho(estado.total)).toString()), fontSize = 12.sp)
                                    Text(textoDoAndamento(porcentagem, restante), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                }
                                TextButton(onClick = { modelo.cancelarModelo(item) }) { Text(traduz("Cancelar")) }
                            }
                        }
                        ModelosWhisper.Estado.Conferindo -> {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(traduz("Conferindo o arquivo…"), fontSize = 12.sp)
                        }
                        ModelosWhisper.Estado.Pronto -> Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(traduz("No celular, pronto para usar."), color = MaterialTheme.colorScheme.secondary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            TextButton(onClick = { modelo.apagarModelo(item) }) { Text(traduz("Apagar")) }
                        }
                        is ModelosWhisper.Estado.Falhou -> {
                            Aviso(estado.motivo)
                            Button(onClick = { modelo.baixarModelo(item) }, enabled = cabe) { Text(traduz("Tentar de novo")) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Painel(conteudo: @Composable () -> Unit) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, Cores.borda),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { conteudo() }
    }
}

/** Uma linha, com reticências no nome e a extensão sempre à vista: "IMG_…-e-mais-2.pdf". */
@Composable
private fun NomeDoArquivo(nome: String) {
    val ponto = nome.lastIndexOf('.').takeIf { it > 0 } ?: nome.length
    Row {
        Text(nome.substring(0, ponto), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Text(nome.substring(ponto), fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
private fun Rotulo(texto: String, modifier: Modifier = Modifier) {
    Text(traduz(texto), color = Cores.ambar, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.SemiBold, modifier = modifier)
}

@Composable
internal fun Aviso(texto: String) {
    Surface(shape = RoundedCornerShape(8.dp), color = Cores.amarelo.copy(alpha = 0.08f), border = BorderStroke(1.dp, Cores.amarelo.copy(alpha = 0.35f))) {
        Row(Modifier.padding(10.dp)) {
            Spacer(Modifier.width(2.dp))
            Text(traduzNumerada(texto), color = Cores.amarelo, fontSize = 13.sp)
        }
    }
}

private fun nomeDoPlano(plano: String) = when (plano) {
    "android" -> "Aplicativo para Android"
    "completo" -> "Tudo, para sempre"
    else -> plano
}

fun tamanho(bytes: Long): String = when {
    bytes <= 0 -> ""
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.0f KB".format(Locale("pt", "BR"), bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(Locale("pt", "BR"), bytes / 1048576.0)
    else -> "%.2f GB".format(Locale("pt", "BR"), bytes / 1073741824.0)
}

internal fun abrirNoNavegador(contexto: Context, endereco: String) {
    runCatching { contexto.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(endereco))) }
}

private fun abrir(contexto: Context, resultado: Resultado) {
    val intencao = Intent(Intent.ACTION_VIEW).setDataAndType(resultado.uri, resultado.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { contexto.startActivity(intencao) }
}

/** A tela vive dentro da MainActivity; a compra da Google Play precisa dela para abrir. */
private fun Context.atividade(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.atividade()
    else -> null
}
