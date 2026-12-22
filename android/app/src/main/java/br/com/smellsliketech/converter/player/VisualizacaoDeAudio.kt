package br.com.smellsliketech.converter.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.converter.traduz
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

internal const val pontosDaOnda = 96

/** Um buffer pré-alocado entre o produtor PCM e o relógio da interface. */
internal class AmostraParaEspectro {
    private val estado = AtomicInteger(livre)
    private val dados = ByteBuffer.allocateDirect(512 * 4).order(ByteOrder.nativeOrder())

    fun publicar(audio: ByteBuffer, quadros: Int) {
        if (quadros < 512 || !estado.compareAndSet(livre, gravando)) return
        val inicio = (quadros - 512) * 4
        for (index in 0 until 512) dados.putInt(index * 4, audio.getInt(inicio + index * 4))
        estado.set(disponivel)
    }

    fun ler(): FloatArray? {
        if (!estado.compareAndSet(disponivel, lendo)) return null
        return try { PlayerNative.audioSpectrum(dados) }
        finally { estado.set(livre) }
    }

    private companion object {
        const val livre = 0
        const val gravando = 1
        const val disponivel = 2
        const val lendo = 3
    }
}

@Composable
internal fun VisualizacaoDeAudio(estado: EstadoDoPlayer) {
    Text(traduz("Espectro de áudio"))
    BarrasDoAudio(if (estado.tocando) estado.espectro?.toList().orEmpty() else emptyList(), false)
    Text(traduz("Forma de onda"))
    BarrasDoAudio(estado.formaDeOnda, true)
}

@Composable
private fun BarrasDoAudio(niveis: List<Float>, centralizar: Boolean) {
    val cor = if (centralizar) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(if (centralizar) 48.dp else 72.dp)) {
        if (niveis.isEmpty()) return@Canvas
        val passo = size.width / niveis.size
        for ((indice, valor) in niveis.withIndex()) {
            val altura = size.height * valor.coerceIn(0f, 1f)
            drawRect(cor, Offset(indice * passo, (size.height - altura) * if (centralizar) .5f else 1f),
                Size((passo - 1).coerceAtLeast(0f), altura))
        }
    }
}
