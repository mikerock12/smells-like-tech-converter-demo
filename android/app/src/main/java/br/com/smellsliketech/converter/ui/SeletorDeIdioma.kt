package br.com.smellsliketech.converter.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.converter.IdiomaDoApp
import br.com.smellsliketech.converter.traduz
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun SeletorDeIdioma() {
    var aberto by rememberSaveable { mutableStateOf(false) }
    var ocupado by remember { mutableStateOf(false) }
    var erro by remember { mutableStateOf(false) }
    var revisao by remember { mutableIntStateOf(0) }
    val escopo = rememberCoroutineScope()
    fun executar(acao: suspend () -> Unit) {
        if (ocupado) return
        ocupado = true
        erro = false
        escopo.launch {
            try { acao() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { erro = true }
            finally { revisao++; ocupado = false }
        }
    }

    TextButton(onClick = { aberto = true }) { Text("🌐 ${traduz("Idioma")}") }
    if (!aberto) return
    AlertDialog(
        onDismissRequest = { if (!ocupado) aberto = false },
        title = { Text(traduz("Idioma da interface")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (ocupado) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (erro) Text(traduz("Não foi possível atualizar o idioma."), color = MaterialTheme.colorScheme.error)
                val instalados = remember(revisao) { IdiomaDoApp.idiomas.filter(IdiomaDoApp::instalado).toSet() }
                IdiomaDoApp.idiomas.forEach { idioma ->
                    Column {
                        Text(idioma.nome)
                        Row {
                            when {
                                idioma.id == IdiomaDoApp.atual -> Text(traduz("Em uso"), color = MaterialTheme.colorScheme.secondary)
                                idioma in instalados -> TextButton(onClick = { executar { IdiomaDoApp.escolher(idioma) } }, enabled = !ocupado) { Text(traduz("Usar idioma")) }
                                else -> TextButton(onClick = { executar { IdiomaDoApp.baixar(idioma) } }, enabled = !ocupado) { Text(traduz("Baixar idioma")) }
                            }
                            if (idioma in instalados && idioma.id != IdiomaDoApp.BASE) {
                                TextButton(onClick = { executar { IdiomaDoApp.excluir(idioma) } }, enabled = !ocupado) { Text(traduz("Excluir idioma")) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { aberto = false }, enabled = !ocupado) { Text(traduz("Fechar")) } },
    )
}
