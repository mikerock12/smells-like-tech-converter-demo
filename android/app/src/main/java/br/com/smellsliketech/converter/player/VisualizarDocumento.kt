package br.com.smellsliketech.converter.player

import br.com.smellsliketech.converter.documento.EditorDeDocumentoActivity
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.converter.traduz
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val limite = 16 * 1024 * 1024
private const val tamanhoDaPagina = 12_000
private val leitura = Dispatchers.IO.limitedParallelism(1)

internal class DocumentoGrandeDemais : Exception()

internal suspend fun textoDoDocumento(contexto: Context, uri: Uri): String? = withContext(leitura) {
    require(uri.scheme == "content")
    val bytes = requireNotNull(contexto.contentResolver.openInputStream(uri)).use { it.readBounded(limite + 1) }
    if (bytes.size > limite) throw DocumentoGrandeDemais()
    PlayerNative.documentPreview(bytes)
}

private fun paginar(texto: String): List<String> = buildList {
    var inicio = 0
    while (inicio < texto.length) {
        var fim = minOf(inicio + tamanhoDaPagina, texto.length)
        if (fim < texto.length) {
            val quebra = texto.lastIndexOf('\n', fim - 1)
            if (quebra >= inicio + tamanhoDaPagina / 2) fim = quebra + 1
            else if (texto[fim].isLowSurrogate()) fim--
        }
        add(texto.substring(inicio, fim))
        inicio = fim
    }
}

@Composable
internal fun VisualizarDocumento(fonte: Fonte, montar: @Composable (PartesDoPlayer) -> Unit) {
    val contexto = LocalContext.current
    var paginas by remember(fonte) { mutableStateOf(emptyList<String>()) }
    var mensagem by remember(fonte) { mutableStateOf("Lendo documento…") }
    var indice by remember(fonte) { mutableIntStateOf(0) }
    var escala by remember(fonte) { mutableFloatStateOf(1f) }
    LaunchedEffect(fonte) {
        try {
            paginas = textoDoDocumento(contexto, fonte.uri)?.let(::paginar).orEmpty()
            if (paginas.isEmpty()) mensagem = "Não foi possível abrir a prévia deste documento."
        } catch (cancelado: CancellationException) { throw cancelado }
        catch (_: DocumentoGrandeDemais) { mensagem = "A prévia de documento abre arquivos de até 16 MiB." }
        catch (_: Exception) { mensagem = "Não foi possível abrir a prévia deste documento." }
        catch (_: LinkageError) { mensagem = "O núcleo do SLT Player não está disponível." }
    }
    montar(PartesDoPlayer(
        visor = { telaCheia ->
            if (paginas.isEmpty()) Text(traduz(mensagem), color = if (telaCheia) Color.White else Color.Unspecified,
                modifier = Modifier.align(Alignment.Center).padding(24.dp))
            else LeituraSelecionavel(paginas[indice.coerceIn(0, paginas.lastIndex)], escala, { escala = it }, telaCheia)
        },
        sobreposicao = {
            if (paginas.isNotEmpty()) FileiraDeBotoesRedondos {
                if (paginas.size > 1) BotaoRedondoDeIcone(IconeDoPlayer.PAGINA_ANTERIOR, traduz("Página anterior")) { if (indice > 0) indice-- }
                BotaoRedondo("A−", traduz("Diminuir o texto")) { escala = (escala / 1.15f).coerceAtLeast(.6f) }
                BotaoRedondo("A+", traduz("Aumentar o texto")) { escala = (escala * 1.15f).coerceAtMost(4f) }
                if (paginas.size > 1) BotaoRedondoDeIcone(IconeDoPlayer.PROXIMA_PAGINA, traduz("Próxima página")) { if (indice + 1 < paginas.size) indice++ }
            }
        },
        ajustes = ajustes@{
            if (paginas.isEmpty()) return@ajustes
            Button(onClick = { EditorDeDocumentoActivity.abrir(contexto, fonte.uri, fonte.nome) }) { Text(traduz("Editar documento")) }
            Text(traduz("Prévia de texto. A apresentação pode diferir do documento original."))
            Text(traduz("Toque e segure no texto para selecionar, copiar ou selecionar tudo. Use dois dedos para ampliar."),
                style = MaterialTheme.typography.bodySmall)
            if (paginas.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(enabled = indice > 0, onClick = { indice-- }) { Text(traduz("Página anterior")) }
                Text("${indice + 1} / ${paginas.size}")
                OutlinedButton(enabled = indice + 1 < paginas.size, onClick = { indice++ }) { Text(traduz("Próxima página")) }
            }
            AjusteNumerado(traduz("Tamanho do texto"), escala * 100f, 60f..400f, 5f, { "${it.toInt()}%" }) { escala = it / 100f }
        },
    ))
}
