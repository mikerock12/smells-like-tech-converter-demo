package br.com.smellsliketech.converter.ui

import br.com.smellsliketech.converter.traduz

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import br.com.smellsliketech.converter.conversao.Opcoes
import br.com.smellsliketech.converter.musica.Apollo
import br.com.smellsliketech.converter.musica.BibliotecaDaMusica
import br.com.smellsliketech.converter.musica.RestauradorDeAudio
import kotlinx.coroutines.launch

/** Restaurar áudio com IA (experimental): tipo de gravação, intensidade e, no Avançado, cada etapa. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun AjustesDoRestaurador(opcoes: Opcoes, mudar: (Opcoes) -> Unit) {
    val atual = runCatching { RestauradorDeAudio.lerOpcoes(opcoes.restauracao) }.getOrDefault(RestauradorDeAudio.Opcoes())
    fun gravar(novo: RestauradorDeAudio.Opcoes) = mudar(opcoes.copy(restauracao = novo.paraJson().toString()))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Dica(traduz("Experimental. O áudio é processado neste celular. A restauração estima e limpa; não recria o master original nem devolve o que a compressão cortou. O original não muda."))
        Text(traduz("Tipo de gravação"), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            RestauradorDeAudio.PERFIS.forEach { p -> FilterChip(atual.perfil == p.id, { gravar(atual.copy(perfil = p.id)) }, { Text(traduz(p.rotulo), fontSize = 12.sp) }) }
        }
        Dica(traduz(RestauradorDeAudio.PERFIS.first { it.id == atual.perfil }.resumo))
        if (atual.perfil == "manual") {
            RestauradorDeAudio.ETAPAS.forEach { (id, rotulo) ->
                val v = atual.etapas[id] ?: 0
                Text("${traduz(rotulo)} ($v)", fontSize = 13.sp)
                Slider(v.toFloat(), { gravar(atual.copy(etapas = atual.etapas + (id to it.toInt()))) }, valueRange = (if (id == "brilho") -100f else 0f)..100f)
            }
        } else {
            Text(traduz("Intensidade ({0}%)", (atual.intensidade).toString()), fontSize = 13.sp)
            Slider(atual.intensidade.toFloat(), { gravar(atual.copy(intensidade = it.toInt())) }, valueRange = 0f..100f, steps = 19)
        }
        if (atual.perfil == "live") {
            Text(traduz("Preservar plateia e ambiência ({0}%)", (atual.preservarAmbiencia).toString()), fontSize = 13.sp)
            Slider(atual.preservarAmbiencia.toFloat(), { gravar(atual.copy(preservarAmbiencia = it.toInt())) }, valueRange = 0f..100f, steps = 19)
        }
        if (atual.perfil != "manual" && Apollo.disponivel) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(traduz("Reparo de compressão por IA (Apollo, experimental)"), Modifier.weight(1f).padding(end = 8.dp), fontSize = 13.sp)
                Switch(atual.ia, { gravar(atual.copy(ia = it)) })
            }
            Dica(traduz("Para MP3/AAC de taxa baixa: o Apollo recria os agudos que a compressão cortou e mantém os graves do original. Fora do perfil MP3, só roda quando os agudos param de repente (compressão), não em microfone ou fita. É pesado no celular: o tempo que falta aparece durante o reparo. Baixa o modelo na primeira vez."))
        }
        if (Apollo.disponivel && (atual.ia || (atual.perfil == "manual" && (atual.etapas["compressao"] ?: 0) > 0))) ModeloApollo()
        Dica(traduz("O formato vem da lista acima. Salvar em WAV ou FLAC não melhora a qualidade por si: só evita perder mais na hora de gravar."))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(traduz("Manter o volume da entrada"), Modifier.weight(1f).padding(end = 8.dp), fontSize = 13.sp)
            Switch(atual.manterVolume, { gravar(atual.copy(manterVolume = it)) })
        }
        Dica(traduz("Ligado, o restaurado sai no mesmo loudness (LUFS) da entrada, para a comparação ser justa: mais alto parece melhor sem ser. Desligado, sai em −14 LUFS, o volume das plataformas de música. Nos dois, o pico fica abaixo de −1 dBTP."))
    }
}

/** O modelo Apollo neste celular: baixar (conferido pelo SHA-256) ou excluir, como os de separação. */
@Composable
private fun ModeloApollo() {
    val contexto = LocalContext.current
    val biblioteca = remember { BibliotecaDaMusica(contexto.applicationContext) }
    val escopo = rememberCoroutineScope()
    var baixado by remember { mutableStateOf(biblioteca.apolloPronto) }
    var andamento by remember { mutableStateOf<Double?>(null) }
    var erro by remember { mutableStateOf<String?>(null) }
    Dica(traduz("Modelo Apollo ({0} MB): {1}", (Apollo.BYTES / 1_000_000).toString(), (if (baixado) "baixado neste celular" else "ainda não baixado (baixa sozinho na primeira vez)").toString()))
    andamento?.let { Dica(traduz("Baixando… {0}%", ((it * 100).toInt()).toString())) } ?: OutlinedButton({
        erro = null
        escopo.launch {
            runCatching {
                if (baixado) biblioteca.excluirApollo()
                else { andamento = 0.0; biblioteca.garantirApollo { f -> andamento = f } }
            }.onFailure { erro = it.message }
            andamento = null
            baixado = biblioteca.apolloPronto
        }
    }) { Text(if (baixado) "Excluir modelo" else "Baixar agora") }
    erro?.let { Dica(it) }
    Dica(Apollo.ATRIBUICAO)
}
