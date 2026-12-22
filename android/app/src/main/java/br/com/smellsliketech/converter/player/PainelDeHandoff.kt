package br.com.smellsliketech.converter.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.converter.traduz

private fun formatarTempoUs(us: Long): String {
    val totalDecimos = (us / 100_000L).coerceAtLeast(0L)
    val decimos = totalDecimos % 10
    val segundos = (totalDecimos / 10) % 60
    val minutos = totalDecimos / 600
    return "%02d:%02d.%d".format(minutos, segundos, decimos)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PainelDeHandoff(
    ehMidia: Boolean,
    posicaoAtualUs: () -> Long,
    intervalo: IntervaloDoPlayer?,
    aoMudarIntervalo: (IntervaloDoPlayer?) -> Unit,
    trilhasDisponiveis: List<Pair<String, String>>,
    trilhaAudioSelecionada: String?,
    aoEscolherTrilhaAudio: (String) -> Unit,
    backupNuvemAtivo: Boolean,
    aoAlternarBackupNuvem: (Boolean) -> Unit,
    aoRestaurarNuvem: () -> Unit,
    avisoBackup: String?,
) {
    var pontoA by remember(intervalo?.inicioUs) { mutableStateOf(intervalo?.inicioUs) }
    var pontoB by remember(intervalo?.fimUs) { mutableStateOf(intervalo?.fimUs) }
    var menuTrilhas by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (ehMidia) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = {
                    val a = posicaoAtualUs().coerceAtLeast(0L)
                    pontoA = a
                    if (pontoB != null && pontoB!! <= a) pontoB = null
                    aoMudarIntervalo(pontoB?.takeIf { it > a }?.let { IntervaloDoPlayer(a, it) })
                }) { Text(traduz("Marcar A")) }

                OutlinedButton(onClick = {
                    val a = pontoA ?: 0L
                    val atual = posicaoAtualUs().coerceAtLeast(0L)
                    val b = if (atual > a) atual else a + 1_000_000L
                    pontoA = a
                    pontoB = b
                    aoMudarIntervalo(IntervaloDoPlayer(a, b))
                }) { Text(traduz("Marcar B")) }

                if (pontoA != null || pontoB != null) {
                    OutlinedButton(onClick = {
                        pontoA = null
                        pontoB = null
                        aoMudarIntervalo(null)
                    }) { Text(traduz("Limpar intervalo")) }
                }

                if (trilhasDisponiveis.size > 1) {
                    OutlinedButton(onClick = { menuTrilhas = true }) {
                        val rotulo = trilhasDisponiveis.firstOrNull { it.first == trilhaAudioSelecionada }?.second
                            ?: trilhasDisponiveis.first().second
                        Text("${traduz("Trilha de áudio")}: $rotulo")
                    }
                    DropdownMenu(expanded = menuTrilhas, onDismissRequest = { menuTrilhas = false }) {
                        trilhasDisponiveis.forEach { (id, rotulo) ->
                            DropdownMenuItem(
                                text = { Text(rotulo) },
                                onClick = {
                                    menuTrilhas = false
                                    aoEscolherTrilhaAudio(id)
                                },
                            )
                        }
                    }
                }
            }
            if (pontoA != null || pontoB != null) {
                val txtA = pontoA?.let(::formatarTempoUs) ?: "—"
                val txtB = pontoB?.let(::formatarTempoUs) ?: "—"
                Text("A $txtA – B $txtB", style = MaterialTheme.typography.bodySmall)
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Checkbox(checked = backupNuvemAtivo, onCheckedChange = aoAlternarBackupNuvem)
            Text(traduz("Backup no SLT Cloud (sem mídia)"), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = aoRestaurarNuvem) { Text(traduz("Restaurar do SLT Cloud")) }
        }
        avisoBackup?.takeIf { it.isNotBlank() }?.let {
            Text(traduz(it), style = MaterialTheme.typography.bodySmall)
        }
    }
}
