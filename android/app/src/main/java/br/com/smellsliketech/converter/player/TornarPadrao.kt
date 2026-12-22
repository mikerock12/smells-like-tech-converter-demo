package br.com.smellsliketech.converter.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Switch
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.converter.traduz

/**
 * Tela/diálogo "Tornar padrão" no Android (§12 / P11.2).
 *
 * Explica claramente o fluxo oficial "Abrir com → Sempre" e oferece o atalho para
 * as configurações do aplicativo, sem tentar forçar associações nem exigir privilégios.
 */
internal object TornarPadraoAndroid {
    /** Os tipos que o SLT Player oferece em "Abrir com", cada um com o seu apelido no manifesto. */
    enum class Familia(val apelido: String, val rotulo: String, val exemplos: String) {
        MUSICA("AbrirComPlayerMusica", "Música", "MP3, M4A, AAC, FLAC, WAV, OGG, Opus"),
        VIDEO("AbrirComPlayerVideo", "Vídeo", "MP4, MKV, WebM, MOV, AVI, 3GP, TS"),
        IMAGEM("AbrirComPlayerImagem", "Imagem", "JPEG, PNG, WebP, GIF, HEIC, AVIF, JPEG XL"),
        DOCUMENTO("AbrirComPlayerDocumento", "Documento", "PDF, Word, Excel, PowerPoint, ODF, EPUB, RTF, TXT"),
    }

    private fun componente(context: Context, familia: Familia) =
        android.content.ComponentName(context.packageName, "br.com.smellsliketech.converter.player.${familia.apelido}")

    fun ativa(context: Context, familia: Familia): Boolean =
        when (context.packageManager.getComponentEnabledSetting(componente(context, familia))) {
            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> false
            else -> true
        }

    /** Liga ou desliga o SLT Player no "Abrir com" deste tipo, sem fechar o app. */
    fun ativar(context: Context, familia: Familia, ligado: Boolean) {
        context.packageManager.setComponentEnabledSetting(componente(context, familia),
            if (ligado) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            android.content.pm.PackageManager.DONT_KILL_APP)
    }

    fun intentConfiguracoesDoApp(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun abrirConfiguracoesDoApp(context: Context): Boolean =
        runCatching {
            context.startActivity(intentConfiguracoesDoApp(context))
            true
        }.getOrDefault(false)
}

@Composable
internal fun BotaoTornarPadrao() {
    val contexto = LocalContext.current
    var aberto by remember { mutableStateOf(false) }
    var erroConfig by remember { mutableStateOf(false) }

    OutlinedButton(
        onClick = { erroConfig = false; aberto = true },
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Text(traduz("Tornar padrão"))
    }

    if (!aberto) return

    AlertDialog(
        onDismissRequest = { aberto = false },
        title = { Text(traduz("Tornar o SLT Player padrão")) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()).semantics { contentDescription = traduz("Instruções para tornar padrão") },
            ) {
                Text(
                    traduz(
                        "No Android, cada tipo de arquivo é escolhido diretamente por você. Ao tocar num arquivo no gerenciador de arquivos, na galeria ou em mensageiros, escolha SLT Player e toque em \"Sempre\".",
                    ),
                )
                Text(
                    traduz(
                        "Para revisar ou limpar escolhas anteriores, abra as configurações do aplicativo e procure \"Abrir por padrão\".",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(traduz("Formatos do SLT Player"), style = MaterialTheme.typography.titleSmall)
                for (familia in TornarPadraoAndroid.Familia.entries) {
                    var ligado by remember(familia) { mutableStateOf(TornarPadraoAndroid.ativa(contexto, familia)) }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text(traduz(familia.rotulo))
                            Text(familia.exemplos, style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = ligado, onCheckedChange = {
                            runCatching { TornarPadraoAndroid.ativar(contexto, familia, it) }.onSuccess { _ -> ligado = it }
                        }, modifier = Modifier.semantics { contentDescription = "${traduz("Abrir com o SLT Player")}: ${traduz(familia.rotulo)}" })
                    }
                }
                if (erroConfig) {
                    Text(
                        traduz("Este aparelho não permitiu abrir as configurações diretamente."),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (TornarPadraoAndroid.abrirConfiguracoesDoApp(contexto)) aberto = false
                    else erroConfig = true
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(traduz("Abrir configurações do app"))
            }
        },
        dismissButton = {
            TextButton(
                onClick = { aberto = false },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(traduz("Fechar"))
            }
        },
    )
}
