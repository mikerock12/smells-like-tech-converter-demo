package br.com.smellsliketech.converter.player

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.converter.traduz

private data class PredefinicaoDeTempo(val nome: String, val velocidade: Float, val modo: ModoDeTonalidade, val semitons: Float = 0f)
private val predefinicoes = listOf(
    PredefinicaoDeTempo("Estudo musical", .75f, ModoDeTonalidade.MANTER),
    PredefinicaoDeTempo("Vocal", 1f, ModoDeTonalidade.INDEPENDENTE, -2f),
    PredefinicaoDeTempo("Câmera lenta", .5f, ModoDeTonalidade.MANTER),
    PredefinicaoDeTempo("Podcast", 1.5f, ModoDeTonalidade.MANTER),
    PredefinicaoDeTempo("Fita", 1.25f, ModoDeTonalidade.ACOMPANHAR),
)

@Composable
internal fun PainelDeAudio(atual: EstadoDoPlayer, servico: ServicoDoPlayer?, video: Boolean) {
    EscolherNoPlayer(traduz("Predefinição de reprodução"), atual.pronto, predefinicoes, { traduz(it.nome) }) {
        servico?.ajustar(velocidade = it.velocidade, semitons = it.semitons, modo = it.modo, cents = 0f)
    }
    OutlinedButton(enabled = atual.pronto, onClick = { servico?.alternarNucleo() }) {
        Text(traduz(if (atual.nucleo) "Voltar à reprodução padrão" else "Usar áudio avançado"))
    }
    if (!atual.nucleo) return
    val taxas = listOf(0, 44100, 48000, 96000, 192000)
    fun taxaRotulo(taxa: Int) = if (taxa == 0) traduz("Taxa da fonte") else "${taxa / 1000f} kHz"
    EscolherNoPlayer("${traduz("Taxa PCM de saída")} · ${taxaRotulo(atual.taxaPcm)}", atual.pronto, taxas, ::taxaRotulo) {
        servico?.mudarTaxaPcm(it)
    }
    if (video) OutlinedButton(enabled = atual.pronto, onClick = { servico?.alternarSoAudio() }) {
        Text(traduz(if (atual.soAudio) "Mostrar vídeo" else "Ouvir só o áudio"))
    }
    OutlinedButton(onClick = { servico?.visualizarAudio(!atual.visualizar) }) {
        Text(traduz("Visualizar áudio") + if (atual.visualizar) " ✓" else "")
    }
    if (atual.visualizar) VisualizacaoDeAudio(atual)
    var expandido by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { expandido = !expandido }) { Text(traduz("Ajustes de áudio")) }
    if (!expandido) return
    val efeitos = atual.efeitos
    fun mudar(valor: EfeitosDoPlayer) { servico?.efeitos(valor) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { mudar(efeitos.copy(ativo = !efeitos.ativo)) }) {
            Text(traduz("Aplicar efeitos de áudio") + if (efeitos.ativo) " ✓" else "")
        }
        OutlinedButton(onClick = { mudar(efeitos.copy(medir = !efeitos.medir)) }) {
            Text(traduz("Medidores de áudio") + if (efeitos.medir) " ✓" else "")
        }
    }
    if (!efeitos.ativo) return
    if (efeitos.medir) Text("${traduz("Pico de áudio")} ${(atual.pico * 100).toInt()}% · ${traduz("Nível RMS")} ${(atual.rms * 100).toInt()}%")
    OutlinedButton(onClick = { mudar(efeitos.copy(normalizar = !efeitos.normalizar)) }) {
        Text(traduz("Normalizar volume por tags") + if (efeitos.normalizar) " ✓" else "")
    }
    ControleDeSom(traduz("Fade in (s)"), efeitos.fadeIn, 0f..8f) { mudar(efeitos.copy(fadeIn = it)) }
    ControleDeSom(traduz("Fade out (s)"), efeitos.fadeOut, 0f..8f) { mudar(efeitos.copy(fadeOut = it)) }
    val saidas = listOf("Estéreo", "Mono", "Só esquerdo", "Só direito", "Trocar esquerda/direita")
    EscolherNoPlayer("${traduz("Canais de saída")} · ${traduz(saidas[efeitos.rota])}", true, saidas.indices.toList(),
        { traduz(saidas[it]) }) { mudar(efeitos.copy(rota = it)) }
    val presets = listOf(
        "Plano" to List(10) { 0f },
        "Realce de voz" to listOf(-8f, -5f, -3f, -1f, 1f, 2f, 4f, 3f, 0f, 0f),
        "Graves" to listOf(5f, 4f, 3f, 1f, 0f, 0f, 0f, 0f, 0f, 0f),
        "Agudos" to listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 3f, 4f),
    )
    EscolherNoPlayer(traduz("Predefinição do equalizador"), true, presets, { traduz(it.first) }) { mudar(efeitos.copy(bandas = it.second)) }
    ControleDeSom(traduz("Pré-amplificação"), efeitos.ganho, -24f..12f) { mudar(efeitos.copy(ganho = it)) }
    ControleDeSom(traduz("Balanço"), efeitos.balanco, -1f..1f) { mudar(efeitos.copy(balanco = it)) }
    ControleDeSom(traduz("Largura estéreo"), efeitos.largura, 0f..2f) { mudar(efeitos.copy(largura = it)) }
    ControleDeSom(traduz("Compressor"), efeitos.compressor, 0f..1f) { mudar(efeitos.copy(compressor = it)) }
    ControleDeSom(traduz("Crossfeed para fones"), efeitos.crossfeed, 0f.. .5f) { mudar(efeitos.copy(crossfeed = it)) }
    if (atual.canaisDaFonte in listOf(3, 5, 6, 8)) {
        ControleDeSom(traduz("Canal central"), efeitos.centro, 0f..2f) { mudar(efeitos.copy(centro = it)) }
    }
    if (atual.canaisDaFonte in listOf(6, 8)) {
        ControleDeSom(traduz("Canal LFE"), efeitos.lfe, 0f..1f) { mudar(efeitos.copy(lfe = it)) }
    }
    listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000).forEachIndexed { banda, frequencia ->
        ControleDeSom("$frequencia Hz", efeitos.bandas[banda], -12f..12f) { ganho ->
            mudar(efeitos.copy(bandas = efeitos.bandas.toMutableList().also { it[banda] = ganho }))
        }
    }
}

@Composable
private fun ControleDeSom(nome: String, valor: Float, faixa: ClosedFloatingPointRange<Float>, atualizar: (Float) -> Unit) {
    Text("$nome · ${"%.2f".format(valor)}")
    Slider(value = valor, onValueChange = atualizar, valueRange = faixa)
}
