package br.com.smellsliketech.converter.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.smellsliketech.converter.conversao.ModeloWhisper
import br.com.smellsliketech.converter.dublagem.DublagensDosEstudios
import br.com.smellsliketech.converter.figurinhas.FigurinhasViewModel
import br.com.smellsliketech.converter.player.LegendaAutomatica
import br.com.smellsliketech.converter.traduz

/** Legenda automática da figurinha: o Whisper do app transcreve o som usado, e cada fala pode ser corrigida. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AbaDasLegendas(modelo: FigurinhasViewModel, abrirModelos: () -> Unit, mudarEstilo: () -> Unit) {
    val contexto = LocalContext.current
    val instalados = LegendaAutomatica.modelosInstalados(contexto)
    var qualidade by rememberSaveable { mutableStateOf("small") }
    var idioma by rememberSaveable { mutableStateOf("pt") }
    val escolhido = instalados.firstOrNull { it.id == qualidade } ?: instalados.firstOrNull()
    val legenda = modelo.camadaDaLegenda
    Dica("O app ouve o vídeo ou o som da figurinha, no próprio celular, e escreve as falas na hora certa. Com o som dublado, a legenda sai no idioma da dublagem.")
    if (!modelo.podeUsarEfeitos) {
        Dica("Legendas precisam de figurinha animada, e esta está num pacote de estáticas. Crie uma figurinha nova para usar legendas.")
        return
    }
    if (!modelo.temFalaParaUsar) Dica("Ponha um vídeo ou um som com fala na figurinha primeiro.")
    else if (escolhido == null) {
        Text(traduz("Baixe um modelo em Modelos de transcrição para gerar a legenda no aparelho."), fontSize = 13.sp)
        OutlinedButton(onClick = abrirModelos) { Text(traduz("Baixar modelo para legendar")) }
    } else {
        Text(traduz("Qualidade"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            instalados.forEach { m: ModeloWhisper -> FilterChip(m == escolhido, { qualidade = m.id }, { Text(traduz(m.rotulo), fontSize = 12.sp) }) }
        }
        Text(traduz("Idioma falado"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((id, nome) in listOf("pt" to "Português", "en" to "Inglês", "es" to "Espanhol", "auto" to "Detectar"))
                FilterChip(id == idioma, { idioma = id }, { Text(traduz(nome), fontSize = 12.sp) })
        }
        Button(onClick = { modelo.gerarLegendas(escolhido, idioma) }, enabled = modelo.trabalhandoNoSom == null && !modelo.gravandoSom) {
            Text(traduz(if (legenda == null) "Gerar legendas automáticas" else "Gerar as legendas de novo"))
        }
    }
    legenda ?: return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TocarNaPrevia(modelo)
        OutlinedButton(onClick = { modelo.selecionarCamada(legenda.id); mudarEstilo() }) { Text(traduz("Fonte, cor e tamanho")) }
        OutlinedButton(onClick = { modelo.excluirCamada(legenda.id) }) { Text(traduz("Tirar as legendas")) }
    }
    Dica("Arraste a legenda na prévia para mudar de lugar. Corrija o texto abaixo; tocar no tempo mostra a fala na figurinha.")
    legenda.falas.forEachIndexed { i, fala ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(fala.texto, { modelo.mudarFala(i, it) }, modifier = Modifier.weight(1f),
                label = { Text(traduz("Fala {0}", i + 1)) })
            AcaoDoEditor(AcaoEditor.EXCLUIR, "Tirar esta fala") { modelo.excluirFala(i) }
        }
        OutlinedButton(onClick = { modelo.mostrarFala(i) }) {
            Text(traduz("{0} s a {1} s", "%.1f".format(fala.inicio.coerceAtLeast(0.0)), "%.1f".format(fala.fim)), fontSize = 12.sp)
        }
    }
}

/** Dublagem do som da figurinha: a mesma do conversor e dos estúdios, só no trecho usado. */
@Composable
internal fun AbaDaDublagem(modelo: FigurinhasViewModel) {
    var opcoes by rememberSaveable { mutableStateOf("") }
    var comLegenda by rememberSaveable { mutableStateOf(true) }
    val rodando = modelo.dublando
    Dica("As falas da figurinha em outro idioma, com vozes novas no lugar das originais. A música e os efeitos continuam. Só o trecho usado é dublado, e tudo acontece no celular.")
    if (rodando != null) {
        AndamentoDaDublagem(rodando)
        return
    }
    if (modelo.som?.dublado == true) {
        OpcoesDoSomDublado(modelo)
        TocarNaPrevia(modelo)
    }
    if (!modelo.temFalaParaUsar) {
        Dica("Ponha um vídeo ou um som com fala na figurinha primeiro.")
        return
    }
    if (DublagensDosEstudios.atual != null) {
        Dica("Outra dublagem está em andamento. Espere ela terminar.")
        return
    }
    AjustesDaDublagem(modelo.arquivoParaDublar, opcoes, soAudio = true, trecho = modelo.segundosParaDublar) { opcoes = it }
    if (!br.com.smellsliketech.converter.dublagem.CatalogoDaDublagem.suportado(LocalContext.current)) return
    if (modelo.podeUsarEfeitos) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(traduz("Pôr a tradução como legenda na figurinha"), fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = comLegenda, onCheckedChange = { comLegenda = it })
    }
    modelo.trabalhandoNoSom?.let { Text(traduz(it), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp) }
    Button(onClick = { modelo.dublar(opcoes, comLegenda && modelo.podeUsarEfeitos) }, enabled = modelo.trabalhandoNoSom == null && !modelo.gravandoSom) {
        Text(traduz(if (modelo.som?.dublado == true) "Dublar de novo" else "Dublar"))
    }
    Dica("A dublagem vira o som da figurinha quando ficar pronta.")
}

@Composable
internal fun OpcoesDoSomDublado(modelo: FigurinhasViewModel) {
    Text(traduz("O som desta figurinha é uma dublagem com vozes criadas por IA."), fontSize = 13.sp)
    if (modelo.som?.doVideo == true) Dica("A dublagem vale para o trecho que foi dublado. Se o corte do vídeo passar a começar antes dele, duble de novo.")
    if (modelo.temSomOriginal) OutlinedButton(onClick = modelo::voltarAoSomOriginal, enabled = modelo.trabalhandoNoSom == null) { Text(traduz("Voltar ao som original")) }
}

@Composable
private fun TocarNaPrevia(modelo: FigurinhasViewModel) {
    if (modelo.animada) OutlinedButton(onClick = { if (modelo.tocandoEfeito) modelo.pararEfeito() else modelo.tocarEfeito() }) {
        Text(traduz(if (modelo.tocandoEfeito) "Parar a prévia" else "Tocar na prévia"))
    }
}
