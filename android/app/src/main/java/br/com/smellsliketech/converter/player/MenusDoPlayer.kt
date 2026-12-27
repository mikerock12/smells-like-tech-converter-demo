package br.com.smellsliketech.converter.player

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.converter.IdiomaDoApp
import br.com.smellsliketech.converter.traduz
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Códigos bibliográficos do ISO 639-2, que o MKV usa e o Java não reconhece. */
private val idiomasBibliograficos = mapOf("ger" to "de", "fre" to "fr", "chi" to "zh", "dut" to "nl", "gre" to "el", "cze" to "cs",
    "rum" to "ro", "slo" to "sk", "per" to "fa", "alb" to "sq", "arm" to "hy", "baq" to "eu", "bur" to "my", "geo" to "ka",
    "ice" to "is", "mac" to "mk", "may" to "ms", "tib" to "bo", "wel" to "cy")

/** "por" vira "Português" no idioma do app; nulo quando o arquivo não diz o idioma. */
internal fun nomeDoIdioma(codigo: String?, tela: Locale = Locale.forLanguageTag(IdiomaDoApp.atual)): String? {
    val base = codigo?.trim()?.lowercase()?.split('-', '_')?.first()?.takeIf { it.length in 2..3 && it !in setOf("und", "mis", "zxx", "mul") } ?: return null
    val curto = if (base.length == 2) base else idiomasBibliograficos[base]
        ?: Locale.getISOLanguages().firstOrNull { runCatching { Locale.forLanguageTag(it).isO3Language == base }.getOrDefault(false) } ?: base
    val nome = Locale.forLanguageTag(curto).getDisplayLanguage(tela)
    return nome.takeIf { it.isNotBlank() }?.replaceFirstChar { it.titlecase(tela) }
}

/** "Faixa 2 · Inglês", pela ordem das faixas de áudio do arquivo. */
internal fun rotuloDaFaixa(ordem: Int, idioma: String?): String =
    listOfNotNull(traduz("Faixa {0}", ordem + 1), nomeDoIdioma(idioma)).joinToString(" · ")

/** O nome com que a legenda do próprio arquivo fica guardada na trilha: é ele que marca a escolhida no menu. */
internal fun nomeDaEmbutida(arquivo: String, legenda: LegendaEmbutida): String = "$arquivo · " +
    listOfNotNull("#${legenda.ordem + 1}", legenda.idioma?.takeIf { it != "und" }, legenda.codec,
        if (legenda.texto) null else traduz("imagem, sem OCR")).joinToString(" · ")

/**
 * O que o menu da barra e o painel de legendas fazem com as trilhas: listar as do arquivo, usar uma
 * delas e abrir outra. Vive com o arquivo aberto, e não com o menu, que some com os controles.
 */
internal class AcoesDeLegenda(
    private val context: Context,
    private val escopo: CoroutineScope,
    private val fonte: Fonte,
    private val sessao: SessaoDeLegendas,
) {
    private val ferramentas = FerramentasDeTexto()
    /** Legendas do próprio arquivo; nulo enquanto procura. */
    var embutidas by mutableStateOf<List<LegendaEmbutida>?>(null)
    var trabalhando by mutableStateOf(false)
        private set
    var codificacao by mutableIntStateOf(0)
    internal var pedirArquivo: () -> Unit = {}
    private var destino = 0

    fun abrirArquivo(trilha: Int) { destino = trilha; pedirArquivo() }

    fun mostrar(trilha: Int, nova: TrilhaDeLegenda?) {
        sessao.trilhas[trilha] = nova
        sessao.selecionada = trilha
        sessao.aviso = nova?.let { "${it.nome} · ${it.falas.size} ${traduz("trechos")}" }
    }

    fun usar(legenda: LegendaEmbutida, trilha: Int) {
        if (trabalhando) return
        val nome = nomeDaEmbutida(fonte.nome, legenda)
        sessao.biblioteca[nome]?.let { mostrar(trilha, it); return }
        trabalhando = true
        sessao.aviso = "Extraindo a legenda do arquivo…"
        escopo.launch {
            try { mostrar(trilha, LegendasEmbutidas.extrair(context, fonte.uri, legenda, ferramentas, nome)) }
            catch (cancelado: CancellationException) { throw cancelado }
            catch (erro: ErroDeLegenda) { sessao.aviso = erro.message }
            catch (_: Exception) { sessao.aviso = "O FFmpeg não conseguiu extrair esta legenda." }
            finally { trabalhando = false }
        }
    }

    internal fun recebido(uri: Uri?) {
        if (uri == null) return
        val trilha = destino
        escopo.launch {
            try {
                val nome = uri.lastPathSegment?.substringAfterLast('/') ?: "legenda"
                val nova = withContext(Dispatchers.IO) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readNBytesAte(Legendas.LIMITE_BYTES + 1) }
                        ?: throw ErroDeLegenda("Não foi possível ler a legenda.")
                    Legendas.ler(ferramentas, nome, bytes, codificacao)
                }
                mostrar(trilha, nova)
            } catch (cancelado: CancellationException) { throw cancelado }
            catch (erro: ErroDeLegenda) { sessao.aviso = erro.message }
            catch (_: Exception) { sessao.aviso = "Não foi possível ler a legenda." }
        }
    }
}

@Composable
internal fun lembrarAcoesDeLegenda(fonte: Fonte, sessao: SessaoDeLegendas, video: Boolean): AcoesDeLegenda {
    val context = LocalContext.current
    val escopo = rememberCoroutineScope()
    val acoes = remember(fonte, sessao) { AcoesDeLegenda(context.applicationContext, escopo, fonte, sessao) }
    val seletor = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { acoes.recebido(it) }
    acoes.pedirArquivo = { seletor.launch(arrayOf("*/*")) }
    LaunchedEffect(acoes) {
        if (!video) return@LaunchedEffect
        TarefasDeLegenda.visto(context)
        acoes.embutidas = try { LegendasEmbutidas.listar(context, fonte.uri, fonte.nome) }
        catch (cancelado: CancellationException) { throw cancelado }
        catch (_: Exception) { emptyList() }
    }
    // Uma legenda já aberta continua no menu depois de trocada ou desativada.
    for (trilha in sessao.trilhas.toList()) LaunchedEffect(trilha) { if (trilha != null) sessao.biblioteca[trilha.nome] = trilha }
    return acoes
}

@Composable
private fun Escolha(texto: String, marcada: Boolean, habilitada: Boolean = true, detalhe: String? = null, aoTocar: () -> Unit) = DropdownMenuItem(
    text = {
        Column {
            Text(texto, maxLines = 2)
            if (detalhe != null) Text(detalhe, style = MaterialTheme.typography.bodySmall)
        }
    },
    leadingIcon = { RadioButton(selected = marcada, onClick = null, enabled = habilitada) },
    enabled = habilitada, onClick = aoTocar, modifier = Modifier.semantics { selected = marcada },
)

@Composable
private fun TituloDoMenu(texto: String) = Text(texto, style = MaterialTheme.typography.titleSmall,
    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))

private val tamanhoDoMenu = Modifier.widthIn(min = 220.dp, max = 340.dp).heightIn(max = 420.dp)

/** Faixa de áudio, ao lado da barra de busca, como nos outros tocadores. */
@Composable
internal fun BotaoDeAudio(estado: EstadoDoPlayer, claro: Boolean, aoAbrirMenu: (Boolean) -> Unit, escolher: (FaixaDeReproducao) -> Unit) {
    var aberto by remember { mutableStateOf(false) }
    fun mudar(novo: Boolean) { aberto = novo; aoAbrirMenu(novo) }
    val faixas = estado.faixas.filter { it.tipo == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO }
    Box {
        BotaoDeIcone(IconeDoPlayer.AUDIO, traduz("Faixa de áudio"), claro, estado.pronto, tamanho = 40.dp) { mudar(true) }
        DropdownMenu(expanded = aberto, onDismissRequest = { mudar(false) }, modifier = tamanhoDoMenu) {
            TituloDoMenu(traduz("Faixa de áudio"))
            if (faixas.isEmpty()) DropdownMenuItem(text = { Text(traduz("Sem faixas de áudio")) }, enabled = false, onClick = {})
            val atual = faixas.firstOrNull { it.indice == estado.faixaDeAudio } ?: faixas.firstOrNull()
            for ((ordem, faixa) in faixas.withIndex()) Escolha(rotuloDaFaixa(ordem, faixa.idioma), faixa == atual) {
                mudar(false)
                if (faixa != atual) escolher(faixa)
            }
        }
    }
}

/** Legendas, ao lado da barra de busca: desativar, escolher, abrir outra, segunda legenda e as demais opções. */
@Composable
internal fun BotaoDeLegendas(fonte: Fonte, sessao: SessaoDeLegendas, acoes: AcoesDeLegenda, claro: Boolean,
    aoAbrirMenu: (Boolean) -> Unit, maisOpcoes: () -> Unit) {
    var aberto by remember { mutableStateOf(false) }
    var trilha by remember { mutableIntStateOf(0) }
    fun mudar(novo: Boolean) { aberto = novo; if (novo) trilha = 0; aoAbrirMenu(novo) }
    val ativa = sessao.trilhas.any { it != null }
    Box {
        BotaoDeIcone(IconeDoPlayer.LEGENDAS, traduz("Legendas"), claro, tamanho = 40.dp, destaque = ativa) { mudar(true) }
        DropdownMenu(expanded = aberto, onDismissRequest = { mudar(false) }, modifier = tamanhoDoMenu) {
            TituloDoMenu(traduz(if (trilha == 0) "Legendas" else "Segunda legenda"))
            val atual = sessao.trilhas[trilha]
            Escolha(traduz("Desativada"), atual == null) { mudar(false); acoes.mostrar(trilha, null) }
            val doArquivo = acoes.embutidas.orEmpty()
            if (acoes.embutidas == null) DropdownMenuItem(text = { Text(traduz("Procurando legendas…")) }, enabled = false, onClick = {})
            for (legenda in doArquivo) {
                val nome = nomeDaEmbutida(fonte.nome, legenda)
                val rotulo = listOfNotNull(traduz("Legenda {0}", legenda.ordem + 1), nomeDoIdioma(legenda.idioma)).joinToString(" · ")
                Escolha(rotulo, atual?.nome == nome, legenda.texto && !acoes.trabalhando,
                    if (legenda.texto) null else traduz("imagem, sem OCR")) { mudar(false); acoes.usar(legenda, trilha) }
            }
            val nomes = doArquivo.map { nomeDaEmbutida(fonte.nome, it) }
            for ((nome, guardada) in sessao.biblioteca.toMap()) if (nome !in nomes)
                Escolha(nome, atual?.nome == nome) { mudar(false); acoes.mostrar(trilha, guardada) }
            HorizontalDivider()
            if (trilha == 0) DropdownMenuItem(text = { Text(traduz("Segunda legenda")) }, onClick = { trilha = 1 })
            DropdownMenuItem(text = { Text(traduz("Abrir legenda…")) }, onClick = { val onde = trilha; mudar(false); acoes.abrirArquivo(onde) })
            DropdownMenuItem(text = {
                Column {
                    Text(traduz("Mais opções de legenda"))
                    Text(traduz("Legenda automática, tradução, sincronia e aparência"), style = MaterialTheme.typography.bodySmall)
                }
            }, onClick = { mudar(false); maisOpcoes() })
        }
    }
}
