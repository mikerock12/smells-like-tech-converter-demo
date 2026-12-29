package br.com.smellsliketech.converter.player

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.text.format.Formatter
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import br.com.smellsliketech.converter.traduz
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun preferencias(contexto: Context) = contexto.getSharedPreferences("player-aparencia", Context.MODE_PRIVATE)
private var escolha by mutableStateOf<Boolean?>(null)
internal fun efeitosDoEspectro(contexto: Context) = escolha ?: preferencias(contexto).getBoolean("argb", true)

@Composable
internal fun AjusteDoEspectro() {
    val contexto = LocalContext.current
    val ligar = efeitosDoEspectro(contexto)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = ligar, onCheckedChange = {
            escolha = it
            preferencias(contexto).edit().putBoolean("argb", it).apply()
        })
        Text(traduz("Efeitos ARGB no espectro de áudio"))
    }
}

private fun dados(contexto: Context, fonte: Fonte): String = buildList {
    add(fonte.nome)
    val leitor = contexto.contentResolver
    try {
        leitor.getType(fonte.uri)?.let { add(it) }
        leitor.openAssetFileDescriptor(fonte.uri, "r")?.use {
            if (it.length >= 0) add(Formatter.formatFileSize(contexto, it.length))
        }
    } catch (_: Exception) { /* O provedor pode omitir o tamanho. */ }
    if (fonte.formato shr 8 !in 1..3) return@buildList
    try {
        val m = MediaMetadataRetriever()
        try {
            m.setDataSource(contexto, fonte.uri)
            fun valor(chave: Int) = m.extractMetadata(chave)?.takeIf { it.isNotBlank() }
            valor(MediaMetadataRetriever.METADATA_KEY_TITLE)?.let { add(it) }
            valor(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.let { add(it) }
            valor(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.let { add(it) }
            valor(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.let { add("%.2f s".format(it / 1000.0)) }
            val largura = valor(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: valor(MediaMetadataRetriever.METADATA_KEY_IMAGE_WIDTH)
            val altura = valor(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: valor(MediaMetadataRetriever.METADATA_KEY_IMAGE_HEIGHT)
            if (largura != null && altura != null) add("$largura × $altura px")
            valor(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()?.let { add("${it / 1000} kb/s") }
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                valor(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.let { add("$it Hz") }
            }
        } finally { m.release() }
    } catch (_: Exception) { /* Metadados opcionais. */ }
}.joinToString("\n")

internal fun compartilharMidia(contexto: Context, fonte: Fonte): Intent {
    val uri = if (fonte.uri.scheme == "file") FileProvider.getUriForFile(contexto,
        "${contexto.packageName}.arquivos", File(requireNotNull(fonte.uri.path))) else fonte.uri
    require(uri.scheme == "content")
    return Intent(Intent.ACTION_SEND).apply {
        type = contexto.contentResolver.getType(uri) ?: android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(fonte.nome.substringAfterLast('.').lowercase()) ?: "*/*"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(fonte.nome, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

@Composable
internal fun AcoesDaMidia(fonte: Fonte, erro: (String) -> Unit) {
    val contexto = LocalContext.current
    var aberto by remember(fonte) { mutableStateOf(false) }
    TextButton(onClick = { aberto = true }) { Text(traduz("Informações da mídia")) }
    TextButton(onClick = {
        try {
            val envio = compartilharMidia(contexto, fonte)
            contexto.startActivity(Intent.createChooser(envio, traduz("Compartilhar")))
        } catch (_: Exception) { erro("Não foi possível compartilhar este arquivo.") }
    }) { Text(traduz("Compartilhar")) }
    if (aberto) {
        val detalhes by produceState(fonte.nome, fonte) {
            value = withContext(Dispatchers.IO) { dados(contexto, fonte) }
        }
        AlertDialog(onDismissRequest = { aberto = false }, title = { Text(traduz("Informações da mídia")) },
            text = { Text(detalhes, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { aberto = false }) { Text(traduz("Fechar")) } })
    }
}
