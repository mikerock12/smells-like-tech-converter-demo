package br.com.smellsliketech.converter.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.converter.cloudsync.AndroidCloudProject
import br.com.smellsliketech.converter.cloudsync.AndroidCloudSyncStore
import br.com.smellsliketech.converter.cloudsync.CloudSyncDuplicates
import br.com.smellsliketech.converter.cloudsync.ServicoDeCloudSync
import br.com.smellsliketech.converter.traduz
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Pesquisa de projetos dos estúdios: sem acentos nem maiúsculas, todas as palavras (a mesma regra do SLT Cloud). */
@Composable
fun PesquisaDeProjetos(texto: String, mudar: (String) -> Unit, modifier: Modifier = Modifier.fillMaxWidth()) {
    OutlinedTextField(
        value = texto,
        onValueChange = mudar,
        singleLine = true,
        label = { Text(traduz("Pesquisar projetos")) },
        modifier = modifier.semantics { contentDescription = "Pesquisar projetos" },
    )
}

fun combinaComAPesquisa(titulo: String, pesquisa: String): Boolean = CloudSyncDuplicates.matchesProjectSearch(titulo, pesquisa)

/**
 * Excluir um projeto pela lista de um estúdio, vinculado ao SLT Cloud: "Só deste aparelho" (o projeto continua na
 * nuvem e nos outros aparelhos) ou "Do SLT Cloud também" (Lixeira de 90 dias, sai de todos os aparelhos).
 * Projeto que nunca foi à nuvem só pode ser apagado daqui.
 */
@Composable
fun DialogoDeExcluirNoEstudio(
    projectId: String,
    titulo: String,
    apagarLocal: () -> Unit,
    aoConcluir: (mensagem: String) -> Unit,
    cancelar: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { AndroidCloudSyncStore(context.applicationContext) }
    var projeto by remember { mutableStateOf<AndroidCloudProject?>(null) }
    var carregado by remember { mutableStateOf(false) }
    LaunchedEffect(projectId) {
        projeto = withContext(Dispatchers.IO) { runCatching { store.activeProject(projectId) }.getOrNull() }
        carregado = true
    }
    if (!carregado) return
    val p = projeto
    val conectado = store.currentSession != null
    val naNuvem = p != null && p.inCloud
    AlertDialog(
        onDismissRequest = cancelar,
        title = { Text(traduz("Excluir \"{0}\"?", titulo)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (naNuvem) {
                    Text(traduz("Só deste aparelho: apaga a cópia daqui e mantém o projeto no SLT Cloud e nos outros aparelhos. Você pode baixar de novo depois."))
                    Text(traduz("Do SLT Cloud também: vai para a Lixeira por 90 dias e sai de todos os aparelhos. Dá para restaurar nesse prazo."))
                } else if (p != null && conectado) {
                    Text(traduz("Este projeto ainda não foi enviado ao SLT Cloud: ele existe só neste aparelho."))
                } else {
                    Text(traduz("O projeto será apagado deste aparelho."))
                }
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                if (naNuvem) {
                    TextButton(onClick = {
                        val ok = runCatching { store.removeFromDevice(projectId) }.getOrDefault(false)
                        if (ok) {
                            apagarLocal()
                            aoConcluir(traduz("\"{0}\" saiu deste aparelho e continua guardado no SLT Cloud.", titulo))
                        } else {
                            aoConcluir(traduz("\"{0}\" ainda tem alterações sem enviar. Sincronize antes de tirar só deste aparelho.", titulo))
                        }
                    }) { Text(traduz("Só deste aparelho")) }
                    TextButton(onClick = {
                        runCatching { store.moveToTrashAndRemoveLocal(projectId) }
                        apagarLocal()
                        if (conectado) ServicoDeCloudSync.iniciarSincronizacao(context, automatico = true)
                        aoConcluir(traduz("\"{0}\" foi para a Lixeira do SLT Cloud (90 dias) e sai de todos os aparelhos na próxima sincronização.", titulo))
                    }) { Text(traduz("Do SLT Cloud também")) }
                } else {
                    TextButton(onClick = {
                        if (p != null) runCatching { store.moveToTrashAndRemoveLocal(projectId) }
                        apagarLocal()
                        aoConcluir(traduz("\"{0}\" foi apagado deste aparelho.", titulo))
                    }) { Text(traduz("Excluir deste aparelho")) }
                }
                TextButton(onClick = cancelar) { Text(traduz("Cancelar")) }
            }
        },
    )
}
