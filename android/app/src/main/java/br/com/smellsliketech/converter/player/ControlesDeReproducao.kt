package br.com.smellsliketech.converter.player

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.converter.traduz
import org.json.JSONArray
import org.json.JSONObject

internal data class FaixaDeReproducao(val indice: Int, val tipo: Int, val idioma: String, val codec: String?)

internal class MemoriaDeReproducao(context: Context) {
    private val preferencias = context.getSharedPreferences("slt-player-reproducao", Context.MODE_PRIVATE)
    private fun ler() = runCatching { JSONObject(preferencias.getString("arquivos", "{}") ?: "{}") }.getOrElse { JSONObject() }
    fun posicao(uri: Uri) = ler().optJSONObject(uri.toString())?.optInt("posicao", 0)?.coerceAtLeast(0) ?: 0
    fun marcadores(uri: Uri): List<Int> {
        val lista = ler().optJSONObject(uri.toString())?.optJSONArray("marcadores") ?: return emptyList()
        return (0 until minOf(32, lista.length())).mapNotNull { lista.optInt(it, -1).takeIf { ms -> ms >= 0 } }
    }

    fun salvar(uri: Uri, posicao: Int? = null, marcadores: List<Int>? = null) {
        val arquivos = ler()
        val chave = uri.toString()
        val registro = arquivos.optJSONObject(chave) ?: JSONObject()
        registro.put("atualizado", System.currentTimeMillis())
        posicao?.let { registro.put("posicao", it) }
        marcadores?.let { registro.put("marcadores", JSONArray(it.take(32))) }
        arquivos.put(chave, registro)
        val antigas = arquivos.keys().asSequence().sortedByDescending { arquivos.optJSONObject(it)?.optLong("atualizado") }.drop(100).toList()
        antigas.forEach(arquivos::remove)
        preferencias.edit().putString("arquivos", arquivos.toString()).apply()
    }
}

internal fun proximoNaFila(atual: Int, total: Int, repetir: Boolean, aleatorio: Boolean): Int {
    if (atual !in 0 until total) return -1
    if (aleatorio && total > 1) {
        val outro = kotlin.random.Random.nextInt(total - 1)
        return if (outro >= atual) outro + 1 else outro
    }
    return if (atual + 1 < total) atual + 1 else if (repetir) 0 else -1
}

private val velocidades = listOf(.25f, .5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f, 3.5f, 4f)

@Composable
internal fun ControlesDeReproducao(fonte: Fonte, atual: EstadoDoPlayer, servico: ServicoDoPlayer?, video: Boolean) {
    val contexto = LocalContext.current
    var capitulos by remember(fonte) { mutableStateOf(emptyList<CapituloDoPlayer>()) }
    var leuCapitulos by remember(fonte) { mutableStateOf(false) }
    var lerCapitulosAgora by remember(fonte) { mutableStateOf(false) }
    LaunchedEffect(lerCapitulosAgora) {
        if (!lerCapitulosAgora) return@LaunchedEffect
        try { capitulos = lerCapitulos(contexto, fonte) }
        catch (cancelado: CancellationException) { throw cancelado }
        catch (_: Exception) { capitulos = emptyList() }
        leuCapitulos = true
    }
    if (video && !leuCapitulos) OutlinedButton(enabled = atual.pronto && !lerCapitulosAgora,
        onClick = { lerCapitulosAgora = true }) { Text(traduz("Capítulos")) }
    if (leuCapitulos && capitulos.isEmpty()) Text(traduz("Nenhum capítulo encontrado."))
    if (capitulos.isNotEmpty()) EscolherNoPlayer(traduz("Capítulos"), atual.pronto, capitulos,
        { "${tempoDoPlayer(it.posicao.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())} · ${it.titulo}" }) { servico?.buscar(it.posicao) }
    var intervalo by remember { mutableStateOf(10) }
    val pronta = atual.pronto && atual.duracao > 0
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = pronta, onClick = { servico?.buscar(atual.posicao - intervalo * 1000L) }) { Text("−$intervalo s") }
        EscolherNoPlayer(traduz("Intervalo de avanço e retrocesso") + " · $intervalo s", pronta, listOf(5, 10, 30),
            { "$it s" }) { intervalo = it }
        OutlinedButton(enabled = pronta, onClick = { servico?.buscar(atual.posicao + intervalo * 1000L) }) { Text("+$intervalo s") }
    }
    EscolherNoPlayer(traduz("Velocidade") + " · ${atual.velocidade}×", atual.pronto, velocidades, { "$it×" }) {
        servico?.ajustar(velocidade = it)
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = pronta, onClick = { servico?.marcarIntervalo(false) }) { Text("A ${atual.inicioAb?.let(::tempoDoPlayer).orEmpty()}") }
        OutlinedButton(enabled = pronta && atual.inicioAb?.let { atual.posicao > it } == true,
            onClick = { servico?.marcarIntervalo(true) }) { Text("B ${atual.fimAb?.let(::tempoDoPlayer).orEmpty()}") }
        if (atual.inicioAb != null) TextButton(onClick = { servico?.limparIntervalo() }) { Text(traduz("Limpar intervalo")) }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = pronta && atual.marcadores.size < 32, onClick = { servico?.marcador() }) { Text(traduz("Adicionar marcador")) }
        for (posicao in atual.marcadores) {
            TextButton(onClick = { servico?.buscar(posicao.toLong()) }) { Text(tempoDoPlayer(posicao)) }
        }
    }
    if (atual.marcadores.isNotEmpty()) EscolherNoPlayer(traduz("Remover marcador"), pronta, atual.marcadores, ::tempoDoPlayer) {
        servico?.marcador(it)
    }
    if (video && atual.fps > 0) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = pronta, onClick = { servico?.quadro(-1) }) { Text(traduz("Quadro anterior")) }
        OutlinedButton(enabled = pronta, onClick = { servico?.quadro(1) }) { Text(traduz("Próximo quadro")) }
    }
    for ((tipo, nome) in listOf(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO to "Trilha de áudio",
        MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO to "Trilha de vídeo")) {
        val faixas = atual.faixas.filter { it.tipo == tipo }
        if (faixas.size > 1) EscolherNoPlayer(traduz(nome), pronta, faixas, {
            "${it.indice + 1} · ${it.idioma}"
        }) { servico?.selecionarFaixa(it) }
    }
    if (atual.tecnica.isNotEmpty()) Text(atual.tecnica)
}

internal fun tempoDoPlayer(ms: Int): String = "%d:%02d.%03d".format(ms / 60000, ms / 1000 % 60, ms % 1000)

@Composable
internal fun <T> EscolherNoPlayer(titulo: String, habilitado: Boolean, itens: List<T>, rotulo: (T) -> String, escolher: (T) -> Unit) {
    var aberto by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(enabled = habilitado, onClick = { aberto = true }) { Text(titulo) }
        DropdownMenu(expanded = aberto, onDismissRequest = { aberto = false }) {
            for (item in itens) DropdownMenuItem(text = { Text(rotulo(item)) }, onClick = {
                aberto = false
                escolher(item)
            })
        }
    }
}
