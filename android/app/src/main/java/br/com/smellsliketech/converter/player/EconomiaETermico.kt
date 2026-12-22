package br.com.smellsliketech.converter.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * Política de proteção térmica e economia de bateria do SLT Player no Android (§12 / P11.3).
 *
 * Reduz visualizações pesadas e sinaliza pausa/restrição de ASR concorrente quando
 * o aparelho está em Economia de Bateria ou sob status térmico moderado/severo.
 */
internal data class EstadoDeEnergiaDoPlayer(
    val economiaDeBateria: Boolean = false,
    val statusTermico: Int = 0,
    val reduzirVisualizacao: Boolean = false,
    val restringirAsrConcorrente: Boolean = false,
    val aviso: String? = null,
)

internal object PoliticaDeEnergiaDoPlayer {
    const val TERMICO_MODERADO = 2 // PowerManager.THERMAL_STATUS_MODERATE (API 29)
    const val TERMICO_SEVERO = 3   // PowerManager.THERMAL_STATUS_SEVERE (API 29)

    fun avaliar(economiaDeBateria: Boolean, statusTermico: Int): EstadoDeEnergiaDoPlayer {
        val aquecido = statusTermico >= TERMICO_MODERADO
        val critico = statusTermico >= TERMICO_SEVERO
        val reduzir = economiaDeBateria || aquecido
        val restringirAsr = economiaDeBateria || aquecido
        val aviso = when {
            critico -> "Aparelho aquecido: efeitos visuais e legenda automática em segundo plano foram reduzidos."
            aquecido -> "Aquecimento moderado detectado: modo econômico do Player ativado."
            economiaDeBateria -> "Economia de bateria ativa: efeitos visuais e processamento em paralelo reduzidos."
            else -> null
        }
        return EstadoDeEnergiaDoPlayer(
            economiaDeBateria = economiaDeBateria,
            statusTermico = statusTermico,
            reduzirVisualizacao = reduzir,
            restringirAsrConcorrente = restringirAsr,
            aviso = aviso,
        )
    }
}

@Composable
internal fun lembrarEstadoDeEnergia(): EstadoDeEnergiaDoPlayer {
    val contexto = LocalContext.current
    val power = remember(contexto) { contexto.getSystemService(PowerManager::class.java) }
    var economia by remember(power) { mutableStateOf(power?.isPowerSaveMode == true) }
    var termico by remember(power) {
        mutableIntStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching { power?.currentThermalStatus ?: 0 }.getOrDefault(0)
            } else {
                0
            },
        )
    }

    DisposableEffect(contexto, power) {
        val receptor = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.action == PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) {
                    economia = power?.isPowerSaveMode == true
                }
            }
        }
        ContextCompat.registerReceiver(
            contexto,
            receptor,
            IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        val ouvinteTermico: PowerManager.OnThermalStatusChangedListener? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && power != null) {
                PowerManager.OnThermalStatusChangedListener { novo -> termico = novo }.also { ouvinte ->
                    runCatching { power.addThermalStatusListener(ouvinte) }
                }
            } else {
                null
            }
        onDispose {
            runCatching { contexto.unregisterReceiver(receptor) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && power != null && ouvinteTermico != null) {
                runCatching { power.removeThermalStatusListener(ouvinteTermico) }
            }
        }
    }

    return remember(economia, termico) { PoliticaDeEnergiaDoPlayer.avaliar(economia, termico) }
}
