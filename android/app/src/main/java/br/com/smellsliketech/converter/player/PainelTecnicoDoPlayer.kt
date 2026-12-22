package br.com.smellsliketech.converter.player

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import br.com.smellsliketech.converter.traduz
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun PainelTecnicoDoPlayer(metricas: MetricasDoPlayer, aoAbrir: (Uri) -> Unit) {
    val contexto = LocalContext.current
    val escopo = rememberCoroutineScope()
    var aberto by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf("") }
    var erro by remember { mutableStateOf<String?>(null) }
    var baixando by remember { mutableStateOf(false) }
    var capacidades by remember { mutableStateOf<String?>(null) }
    var revisao by remember { mutableIntStateOf(0) }
    val exportar = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { destino ->
        if (destino != null) runCatching {
            contexto.contentResolver.openOutputStream(destino, "wt")?.use { it.write(metricas.diagnostico().toByteArray()) }
        }.onFailure { erro = "Não foi possível exportar o diagnóstico." }
    }
    OutlinedButton(onClick = { aberto = !aberto; revisao++ }, modifier = Modifier.semantics {
        contentDescription = traduz("Informações técnicas")
    }) { Text(traduz("Informações técnicas")) }
    if (!aberto) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(url, { if (it.length <= 2048) url = it }, label = { Text(traduz("Abrir URL HTTP(S) pública")) },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !baixando && url.isNotBlank(), onClick = {
                baixando = true
                erro = null
                escopo.launch {
                    try {
                        val remoto = withContext(Dispatchers.IO) { baixarParaOPlayer(contexto, url.trim()) }
                        aoAbrir(remoto)
                        url = ""
                    } catch (cancelado: CancellationException) { throw cancelado }
                    catch (falha: Exception) { erro = falha.message ?: "Não foi possível abrir a URL remota." }
                    finally { baixando = false }
                }
            }) { Text(traduz(if (baixando) "Baixando…" else "Abrir URL")) }
            OutlinedButton(onClick = {
                capacidades = runCatching { JSONObject(ProtocoloDoPlayer.capacidades(2, 3)).toString(2) }
                    .getOrElse { it.message }
            }) { Text(traduz("Consultar capabilities")) }
        }
        Text(traduz("Sem cookies nem abertura automática. Redes locais e privadas são bloqueadas; cada redirect e DNS é revalidado."),
            style = MaterialTheme.typography.bodySmall)
        erro?.let { Text(traduz(it), color = MaterialTheme.colorScheme.error) }
        Text("${traduz("Métricas locais")} · $revisao", style = MaterialTheme.typography.titleSmall)
        Text("open_us: ${metricas.aberturaUs ?: "—"}\nlast_seek_us: ${metricas.buscaUs ?: "—"}\n" +
            "dropped_frames: ${traduz("não exposto")}\nbuffered_bytes: ${metricas.bytesDeBuffer}\n" +
            "estimated_memory_bytes: ${metricas.memoriaEstimada}")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { revisao++ }) { Text(traduz("Atualizar métricas")) }
            OutlinedButton(onClick = { exportar.launch("slt-player-diagnostico.json") }) { Text(traduz("Exportar diagnóstico")) }
        }
        capacidades?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

private fun baixarParaOPlayer(contexto: Context, entrada: String): Uri {
    val validada = PoliticaRemota.validar(entrada)
    val nome = validada.path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        ?.replace(Regex("[^A-Za-z0-9._-]"), "_")?.takeLast(160) ?: "remoto"
    val pasta = File(contexto.cacheDir, "player-remoto").apply { mkdirs() }
    val destino = File(pasta, "${java.util.UUID.randomUUID()}-$nome")
    FonteRemota().baixar(entrada, destino)
    return FileProvider.getUriForFile(contexto, "${contexto.packageName}.arquivos", destino)
}
