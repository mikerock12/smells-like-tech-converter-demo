package br.com.smellsliketech.converter.ui

import android.net.Uri
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import br.com.smellsliketech.converter.player.EnvioDoPlayer
import br.com.smellsliketech.converter.traduz

@Composable
internal fun ImportarDoPlayer(envio: EnvioDoPlayer?, habilitado: Boolean, importar: (Uri) -> Unit) {
    if (envio != null && !envio.importado) OutlinedButton(onClick = { importar(envio.uri) }, enabled = habilitado) {
        Text("${traduz("Adicionar arquivo do SLT Player")} · ${envio.nome}")
    }
}
