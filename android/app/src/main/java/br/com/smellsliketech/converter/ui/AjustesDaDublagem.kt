package br.com.smellsliketech.converter.ui

import android.media.MediaMetadataRetriever
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.smellsliketech.converter.conversao.Trabalho
import br.com.smellsliketech.converter.conversao.textoDoAndamento
import br.com.smellsliketech.converter.dublagem.CatalogoDaDublagem
import br.com.smellsliketech.converter.dublagem.DenunciaDeIa
import br.com.smellsliketech.converter.dublagem.DublagensDosEstudios
import br.com.smellsliketech.converter.dublagem.ModelosDaDublagem
import br.com.smellsliketech.converter.dublagem.OpcoesDaDublagem
import br.com.smellsliketech.converter.dublagem.RelogioDaDublagem
import br.com.smellsliketech.converter.traduz
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun duracaoEmTexto(segundos: Int) = when {
    segundos < 60 -> "$segundos s"
    segundos < 3600 -> "${(segundos + 59) / 60} min"
    else -> "${segundos / 3600} h ${segundos % 3600 / 60} min"
}

/**
 * Idioma, qualidade e ajustes da dublagem, com o que cada qualidade exige neste celular: quanto baixa,
 * quanta memória usa e quanto deve demorar neste vídeo. Serve ao conversor, aos estúdios e às figurinhas
 * ([trecho] é quanto do arquivo vai ser dublado, em segundos).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AjustesDaDublagem(arquivo: Uri?, json: String, soAudio: Boolean = false, trecho: Double? = null, mudarJson: (String) -> Unit) {
    val contexto = LocalContext.current.applicationContext
    val catalogo = remember { CatalogoDaDublagem.obter(contexto) }
    val modelos = remember { ModelosDaDublagem(contexto, catalogo) }
    val relogio = remember { RelogioDaDublagem(contexto, catalogo) }
    val escopo = rememberCoroutineScope()
    val opcoes = remember(json) { OpcoesDaDublagem.ler(json, catalogo) }
    fun mudar(nova: OpcoesDaDublagem) = mudarJson(nova.paraJson().toString())
    var segundos by remember(arquivo) { mutableStateOf(0.0) }
    var faltas by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var conferir by remember { mutableStateOf(0) }
    var aviso by remember { mutableStateOf("") }
    var mais by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(arquivo, trecho) {
        segundos = trecho ?: withContext(Dispatchers.IO) {
            val leitor = MediaMetadataRetriever()
            try {
                arquivo?.let { leitor.setDataSource(contexto, it) }
                leitor.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.div(1000.0) ?: 0.0
            } catch (_: Exception) { 0.0 } finally { leitor.release() }
        }
    }
    LaunchedEffect(opcoes.idioma, conferir) {
        faltas = withContext(Dispatchers.IO) { catalogo.doAparelho.associate { it.id to modelos.falta(catalogo.chavesDe(it, opcoes.idioma)) } }
    }
    if (!CatalogoDaDublagem.suportado(contexto)) {
        Text(traduz("A dublagem precisa de um celular com processador ARM de 64 bits."), color = Cores.amarelo, fontSize = 13.sp)
        return
    }
    Text(traduz("Dublar para"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((id, rotulo) in catalogo.idiomas) FilterChip(selected = id == opcoes.idioma, label = { Text(traduz(rotulo), fontSize = 12.sp) }, onClick = {
            mudar(opcoes.copy(idioma = id, modelo = opcoes.modelo.takeIf { catalogo.modelo(it).fala(id) } ?: "rapida"))
        })
    }
    Text(traduz("Qualidade da dublagem"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
    for (m in catalogo.doAparelho) {
        val pode = m.fala(opcoes.idioma)
        val exige = if (!pode) listOf(m.tecnico, traduz("disponível em português, inglês e espanhol")) else listOf(
            m.tecnico + " · " + (faltas[m.id] ?: 0L).let { if (it > 0) traduz("baixa {0} uma vez", Formatter.formatShortFileSize(contexto, it)) else traduz("modelos já baixados") },
            traduz("Precisa de cerca de {0} de memória livre", Formatter.formatShortFileSize(contexto, m.memoriaMb * 1_000_000L)),
            if (segundos > 0) traduz("Tempo estimado para este arquivo: cerca de {0}", duracaoEmTexto(relogio.estimar(segundos, m.id)))
            else traduz("Tempo estimado: cerca de {0} para cada minuto", duracaoEmTexto(relogio.estimar(60.0, m.id))))
        Row(Modifier.fillMaxWidth().clickable(enabled = pode) { mudar(opcoes.copy(modelo = m.id)) }, verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = m.id == opcoes.modelo, enabled = pode, onClick = { mudar(opcoes.copy(modelo = m.id)) })
            Column(Modifier.weight(1f)) {
                Text(traduz(m.rotulo), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(traduz(m.resumo), fontSize = 12.sp)
                Text(exige.joinToString("\n"), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Dica("Os tempos são estimativas: cada dublagem mede a velocidade desta máquina e a próxima previsão fica mais certa.")
    // O Android reserva parte da memória: abaixo desta folga o sistema pode encerrar o motor.
    if (CatalogoDaDublagem.memoriaDoAparelho(contexto) < catalogo.modelo(opcoes.modelo).memoriaMb * 1_000_000L * 2)
        Text(traduz("Este celular tem pouca memória para a dublagem. Feche outros apps antes; se ela parar, tente de novo e ela continua de onde parou."), color = Cores.amarelo, fontSize = 12.sp)
    Dica("A Qualidade máxima (VoxCPM2) não cabe no celular: ela roda no aplicativo do Windows, com a sua VPS ou o Colab.")
    Dica("Para refazer uma música cantada em outro idioma (experimental, ACE-Step 1.5), use o aplicativo do Windows: ela roda numa placa NVIDIA de 12 GB, na sua VPS ou no Colab.")

    @Composable
    fun Chave(titulo: String, ligada: Boolean, aoMudar: (Boolean) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
        Text(traduz(titulo), fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = ligada, onCheckedChange = aoMudar)
    }
    Chave("Mais ajustes da dublagem", mais) { mais = it }
    if (mais) {
        Text(traduz("Idioma falado no original"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((id, nome) in OpcoesDaDublagem.ORIGENS) FilterChip(id == opcoes.origem, { mudar(opcoes.copy(origem = id)) }, { Text(traduz(nome), fontSize = 12.sp) })
        }
        Text("${traduz("Quantas pessoas falam (0 descobre sozinho)")}: ${opcoes.pessoas}", fontSize = 12.sp)
        DeslizanteComAjusteFino(opcoes.pessoas.toFloat(), { mudar(opcoes.copy(pessoas = Math.round(it))) }, 0f..20f, 1f, traduz("Pessoas que falam"))
        Text(traduz("Música e efeitos: {0}", "${opcoes.fundo}%"), fontSize = 12.sp)
        DeslizanteComAjusteFino(opcoes.fundo.toFloat(), { mudar(opcoes.copy(fundo = Math.round(it))) }, 0f..200f, 5f, traduz("Música e efeitos"))
        if (!soAudio) {
            Chave("Guardar o áudio original como segunda faixa", opcoes.manterOriginal) { mudar(opcoes.copy(manterOriginal = it)) }
            Chave("Acrescentar a tradução como legenda", opcoes.legenda) { mudar(opcoes.copy(legenda = it)) }
        }
        TextButton(onClick = {
            escopo.launch {
                aviso = if (modelos.apagar()) "Modelos da dublagem apagados deste aparelho." else "Os modelos estão em uso. Espere a dublagem terminar."
                conferir++
            }
        }) { Text(traduz("Apagar os modelos da dublagem deste aparelho")) }
        if (aviso.isNotEmpty()) Dica(aviso)
        Dica("Se o arquivo já tem legenda salva no SLT Player, ela é usada no lugar da transcrição.")
    }
    Dica("Pode trocar de app ou apagar a tela: o andamento fica na barra de notificações, e o Converter avisa quando terminar. Se algo interromper, a dublagem do mesmo arquivo continua de onde parou.")
    Dica("As vozes são criadas por IA. Use em gravações suas ou que você tem direito de usar, e não imite a voz de alguém sem autorização.")
    DenunciarConteudoDeIa(opcoes.modelo, opcoes.idioma)
}

/** Denúncia de voz ou fala criada por IA, sem sair do app. */
@Composable
private fun DenunciarConteudoDeIa(modelo: String, idioma: String) {
    var aberta by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { aberta = true }) { Text(traduz("Denunciar conteúdo criado por IA")) }
    if (!aberta) return
    val escopo = rememberCoroutineScope()
    var motivo by rememberSaveable { mutableStateOf(DenunciaDeIa.MOTIVOS.first().first) }
    var enviando by remember { mutableStateOf(false) }
    var resultado by remember { mutableStateOf<Boolean?>(null) }
    AlertDialog(
        onDismissRequest = { aberta = false },
        title = { Text(traduz("Denunciar conteúdo criado por IA")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (resultado == true) Text(traduz("Denúncia enviada. Vamos analisar. Para contar mais, escreva para converter@smellsliketech.com.br."))
                else {
                    Text(traduz("O que há de errado com a voz ou a fala criada?"))
                    for ((id, nome) in DenunciaDeIa.MOTIVOS) Row(Modifier.fillMaxWidth().clickable { motivo = id }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = id == motivo, onClick = { motivo = id })
                        Text(traduz(nome))
                    }
                    Dica("Vai só o motivo, a versão do app, a qualidade escolhida e o idioma. Nenhum arquivo, texto ou identificação é enviado.")
                    if (resultado == false) Text(traduz("Não foi possível enviar agora. Confira a internet e tente de novo."), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            if (resultado != true) TextButton(enabled = !enviando, onClick = {
                enviando = true
                escopo.launch { resultado = DenunciaDeIa.enviar(motivo, modelo, idioma); enviando = false }
            }) { Text(traduz("Enviar denúncia")) }
        },
        dismissButton = { TextButton(onClick = { aberta = false }) { Text(traduz("Fechar")) } },
    )
}

/** A dublagem de um clipe em andamento, sem travar a edição do projeto. */
@Composable
internal fun AndamentoDaDublagem(t: Trabalho) {
    Text(traduz("Dublando em segundo plano: pode continuar editando."), fontSize = 13.sp)
    Text(traduz(t.etapa), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    LinearProgressIndicator(progress = { t.progresso / 100f }, modifier = Modifier.fillMaxWidth())
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(textoDoAndamento(t.progresso, t.restante), fontSize = 12.sp, modifier = Modifier.weight(1f))
        TextButton(onClick = DublagensDosEstudios::cancelar) { Text(traduz("Cancelar a dublagem")) }
    }
}
