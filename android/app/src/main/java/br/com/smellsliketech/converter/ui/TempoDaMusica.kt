package br.com.smellsliketech.converter.ui

import br.com.smellsliketech.converter.traduz

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.smellsliketech.converter.musica.ClipeMusical
import br.com.smellsliketech.converter.musica.FaixaMusical
import br.com.smellsliketech.converter.musica.Musica
import br.com.smellsliketech.converter.musica.MusicaViewModel
import br.com.smellsliketech.converter.musica.ProjetoMusical
import br.com.smellsliketech.converter.musica.TransformacaoDaMusica

@Composable
fun AbaDeTempoETom(modelo: MusicaViewModel, projeto: ProjetoMusical) {
    val clipes = projeto.faixas.flatMap { f -> f.clipes.filter { !it.mudo }.map { f to it } }
    if (clipes.isEmpty()) {
        Column(Modifier.padding(16.dp)) { Text(traduz("Importe ou grave um áudio para ajustar tempo e tom.")) }
        return
    }
    var escolhido by rememberSaveable { mutableStateOf<String?>(null) }
    var ouvirMaster by rememberSaveable { mutableStateOf(false) }
    var origem by rememberSaveable { mutableStateOf<String?>(null) }
    var destino by rememberSaveable { mutableStateOf<String?>(null) }
    val atual = clipes.firstOrNull { it.second.id == escolhido } ?: clipes.first()
    val referencia = clipes.firstOrNull { it.second.id == origem } ?: clipes.first()
    val alvo = clipes.firstOrNull { it.second.id == destino } ?: clipes.getOrElse(1) { clipes.first() }
    val (faixa, clipe) = atual
    val midia = projeto.midias.first { it.id == clipe.midia }
    fun mudarClipe(juntar: String? = null, f: (ClipeMusical) -> ClipeMusical) = modelo.mudarFaixa(faixa.id, juntar) { t ->
        t.copy(clipes = t.clipes.map { if (it.id == clipe.id) f(it) else it })
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(traduz("Master · mistura completa"), fontWeight = FontWeight.Bold)
                Text(traduz("Aplicado à prévia da master e à exportação da mistura. A linha do tempo mantém o ritmo da edição."))
                Text(traduz("Velocidade da master · {0}%", (Musica.arredondar(projeto.master.velocidade * 100)).toString()))
                AjusteDaMusica("Velocidade da master", projeto.master.velocidade * 100, 25.0, 400.0, 1.0) { valor ->
                    modelo.mudar("velocidade-master") { it.copy(master = it.master.copy(velocidade = valor / 100)) }
                }
                Text(traduz("Transposição da master · {0} semitons", (Musica.arredondar(projeto.master.semitons)).toString()))
                AjusteDaMusica("Transposição da master", projeto.master.semitons, -12.0, 12.0, 1.0) { valor ->
                    modelo.mudar("tom-master") { it.copy(master = it.master.copy(semitons = valor)) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(traduz("Preservar o tom da master"), Modifier.weight(1f))
                    Switch(projeto.master.preservarTom, { ligado ->
                        modelo.mudar { it.copy(master = it.master.copy(preservarTom = ligado)) }
                    }, Modifier.semantics { contentDescription = traduz("Preservar o tom da master") })
                }
                OutlinedButton(onClick = { ouvirMaster = true }, enabled = modelo.gravando == null && modelo.andamento == null) {
                    Text(traduz("Ouvir a master"))
                }
            }
        }
        Text(traduz("Tempo e tom por clipe"), fontWeight = FontWeight.Bold, fontSize = 18.sp)
        SeletorDeClipe("Clipe para editar ou analisar", clipes, atual.second.id) { escolhido = it }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(traduz("1. Identificar o áudio"), fontWeight = FontWeight.Bold)
                Button(onClick = { modelo.analisar(clipe.id) }, enabled = modelo.andamento == null, modifier = Modifier.fillMaxWidth().semantics { contentDescription = traduz("Identificar BPM e tonalidade") }) { Text(traduz("Identificar BPM e tonalidade")) }
                modelo.analises[clipe.id]?.let { r ->
                    Text("${r.bpm?.let { "$it BPM" } ?: traduz("BPM não identificado")} · ${r.tonalidade ?: traduz("Tonalidade não identificada")}", fontWeight = FontWeight.Bold)
                }
                Text(traduz("São estimativas feitas no celular. Em músicas com tempo livre ou muitos instrumentos, confira de ouvido."), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(traduz("2. Mais rápida ou mais lenta"), fontWeight = FontWeight.Bold)
                Text("${Musica.arredondar((clipe.velocidade ?: 1.0) * 100)}% · ${"%.2f".format(clipe.duracao.toDouble() / projeto.taxa)} s", fontWeight = FontWeight.Bold)
                AjusteDaMusica("Velocidade de ${clipe.nome ?: faixa.nome}", (clipe.velocidade ?: 1.0) * 100, 25.0, 400.0, 1.0, valorTexto = "${Musica.arredondar((clipe.velocidade ?: 1.0) * 100)}%") { v ->
                    mudarClipe("velocidade-${clipe.id}") { TransformacaoDaMusica.comVelocidade(it, midia, v / 100) }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(traduz("Preservar o tom"), fontWeight = FontWeight.Bold)
                        Text(traduz("Ligado: muda a duração sem mudar a afinação. Desligado: velocidade e tom mudam juntos, como numa fita."), fontSize = 12.sp)
                    }
                    Switch(clipe.preservarTom ?: true, { ligado -> mudarClipe { it.copy(preservarTom = ligado) } }, Modifier.semantics { contentDescription = traduz("Preservar o tom ao mudar a velocidade") })
                }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(traduz("3. Subir ou descer a tonalidade"), fontWeight = FontWeight.Bold)
                val tom = clipe.semitons ?: 0.0
                Text(traduz("{0}{1} semitons", (if (tom > 0) "+" else "").toString(), (Musica.arredondar(tom)).toString()), fontWeight = FontWeight.Bold)
                AjusteDaMusica("Transposição de ${clipe.nome ?: faixa.nome}", tom, -12.0, 12.0, 1.0, valorTexto = "${if (tom > 0) "+" else ""}${Musica.arredondar(tom)}") { v ->
                    mudarClipe("tom-${clipe.id}") { it.copy(semitons = v) }
                }
                Text(traduz("Uma oitava tem 12 semitons. A duração não muda ao transpor."), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(traduz("4. Igualar o ritmo de outra faixa"), fontWeight = FontWeight.Bold)
                SeletorDeClipe("Ritmo de referência", clipes, referencia.second.id) { origem = it }
                SeletorDeClipe("Clipe que vai mudar", clipes, alvo.second.id) { destino = it }
                OutlinedButton(onClick = { modelo.analisar(referencia.second.id); modelo.analisar(alvo.second.id) }, enabled = modelo.andamento == null, modifier = Modifier.fillMaxWidth()) { Text(traduz("Identificar o BPM dos dois")) }
                val bpmOrigem = modelo.analises[referencia.second.id]?.bpm
                val bpmDestino = modelo.analises[alvo.second.id]?.bpm
                Text(traduz("Referência: {0} · destino: {1}", (bpmOrigem?.let { "$it BPM" } ?: "—").toString(), (bpmDestino?.let { "$it BPM" } ?: "—").toString()), fontSize = 13.sp)
                Button(onClick = { modelo.igualarRitmo(referencia.second.id, alvo.second.id) }, enabled = referencia.second.id != alvo.second.id && bpmOrigem != null && bpmDestino != null, modifier = Modifier.fillMaxWidth().semantics { contentDescription = traduz("Aplicar o ritmo da referência") }) { Text(traduz("Aplicar o ritmo da referência")) }
                Text(traduz("O destino é acelerado ou desacelerado com o tom preservado. Você pode escolher qualquer clipe como origem e qualquer outro como destino."), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (ouvirMaster) PreviaDaMaster(modelo, projeto) { ouvirMaster = false }
}

@Composable
private fun PreviaDaMaster(modelo: MusicaViewModel, projeto: ProjetoMusical, fechar: () -> Unit) {
    val cache = LocalContext.current.cacheDir
    var estado by rememberSaveable { mutableStateOf("Montando a prévia…") }
    LaunchedEffect(projeto) {
        val pasta = java.io.File(cache, "musica-master-${java.util.UUID.randomUUID()}")
        val player = android.media.MediaPlayer()
        try {
            val arquivo = modelo.gerarPreviaDaMaster(projeto, pasta)
            player.setDataSource(arquivo.absolutePath)
            player.setOnPreparedListener { it.start(); estado = "Tocando a mistura completa com tempo e tom da master." }
            player.setOnCompletionListener { estado = "Prévia concluída." }
            player.setOnErrorListener { _, _, _ -> estado = "Não foi possível ouvir a master."; true }
            player.prepareAsync()
            kotlinx.coroutines.awaitCancellation()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            estado = e.message ?: "Não foi possível montar a prévia."
        } finally {
            player.release()
            pasta.deleteRecursively()
        }
    }
    AlertDialog(onDismissRequest = fechar, title = { Text(traduz("Prévia da master")) }, text = { Text(estado) },
        confirmButton = { TextButton(onClick = fechar) { Text(traduz("Fechar")) } })
}

@Composable
private fun SeletorDeClipe(rotulo: String, clipes: List<Pair<FaixaMusical, ClipeMusical>>, selecionado: String, mudar: (String) -> Unit) {
    var aberto by rememberSaveable { mutableStateOf(false) }
    val atual = clipes.first { it.second.id == selecionado }
    Text(traduz(rotulo), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { aberto = true }, Modifier.fillMaxWidth().semantics { contentDescription = traduz(rotulo) }) {
            Text("${atual.first.nome} · ${atual.second.nome ?: traduz("Clipe")}", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(aberto, { aberto = false }) {
            clipes.forEach { (faixa, clipe) -> DropdownMenuItem(text = { Text("${faixa.nome} · ${clipe.nome ?: traduz("Clipe")}", maxLines = 2, overflow = TextOverflow.Ellipsis) }, onClick = { mudar(clipe.id); aberto = false }) }
        }
    }
}
