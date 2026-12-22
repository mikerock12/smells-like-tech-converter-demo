package br.com.smellsliketech.converter.player

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.converter.traduz
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Regras puras dos gestos de vídeo no Android (§12 / P11.1):
 * - Deslizar horizontal: seek proporcional (até ±60 s por largura de tela).
 * - Deslizar vertical na metade esquerda: brilho da janela (0.05..1.0, sem permissão de sistema).
 * - Deslizar vertical na metade direita: volume de mídia do sistema (STREAM_MUSIC).
 * - Toque duplo: terço esquerdo -10 s, centro reproduzir/pausar, terço direito +10 s.
 * - Pinça: zoom de 1.0× a 3.0×.
 * - Acessibilidade: desativado automaticamente se exploração por toque (TalkBack) estiver ativa.
 */
internal enum class AcaoToqueDuplo { VOLTAR_10S, ALTERNAR_REPRODUCAO, AVANCAR_10S }

internal object GestosDoPlayerRegras {
    fun calcularSeekMs(posicaoAtualMs: Long, duracaoMs: Long, deltaX: Float, larguraPx: Float): Long {
        if (duracaoMs <= 0L || larguraPx <= 0f) return posicaoAtualMs.coerceAtLeast(0L)
        val janelaMs = minOf(duracaoMs, 60_000L)
        val deslocamento = ((deltaX / larguraPx) * janelaMs).toLong()
        return (posicaoAtualMs + deslocamento).coerceIn(0L, duracaoMs)
    }

    fun calcularBrilho(atual: Float, deltaY: Float, alturaPx: Float): Float {
        if (alturaPx <= 0f) return atual.coerceIn(0.05f, 1f)
        val base = if (atual < 0f) 0.5f else atual
        return (base - (deltaY / alturaPx)).coerceIn(0.05f, 1f)
    }

    fun calcularVolume(atual: Int, maximo: Int, deltaY: Float, alturaPx: Float): Int {
        if (maximo <= 0 || alturaPx <= 0f) return 0
        val variacao = ((-deltaY / alturaPx) * maximo).roundToInt()
        return (atual + variacao).coerceIn(0, maximo)
    }

    fun calcularZoom(zoomAtual: Float, fator: Float): Float {
        if (!zoomAtual.isFinite() || !fator.isFinite() || fator <= 0f) return 1f
        return (zoomAtual * fator).coerceIn(1f, 3f)
    }

    fun classificarToqueDuplo(x: Float, larguraPx: Float): AcaoToqueDuplo {
        if (larguraPx <= 0f) return AcaoToqueDuplo.ALTERNAR_REPRODUCAO
        val fracao = x / larguraPx
        return when {
            fracao < 1f / 3f -> AcaoToqueDuplo.VOLTAR_10S
            fracao > 2f / 3f -> AcaoToqueDuplo.AVANCAR_10S
            else -> AcaoToqueDuplo.ALTERNAR_REPRODUCAO
        }
    }

    fun gestosPermitidos(usuarioHabilitou: Boolean, talkBackAtivo: Boolean, emPip: Boolean): Boolean =
        usuarioHabilitou && !talkBackAtivo && !emPip
}

internal fun talkBackAtivo(context: Context): Boolean {
    val am = context.getSystemService(AccessibilityManager::class.java)
    return am?.isTouchExplorationEnabled == true
}

@Composable
internal fun CamadaDeGestosDoVideo(
    activity: Activity?,
    emPip: Boolean,
    posicaoMs: Long,
    duracaoMs: Long,
    tocando: Boolean,
    gestosHabilitados: Boolean,
    zoom: Float,
    aoAlterarZoom: (Float) -> Unit,
    aoBuscar: (Long) -> Unit,
    aoAlternarReproducao: () -> Unit,
    modifier: Modifier = Modifier,
    /** Toque simples: mostra ou esconde os controles por cima do vídeo. */
    aoTocar: (() -> Unit)? = null,
    conteudo: @Composable BoxScope.() -> Unit,
) {
    val contexto = LocalContext.current
    val audio = remember(contexto) { contexto.getSystemService(AudioManager::class.java) }
    val ativo = GestosDoPlayerRegras.gestosPermitidos(gestosHabilitados, talkBackAtivo(contexto), emPip)
    var indicador by remember { mutableStateOf<String?>(null) }
    var brilhoAtual by remember(activity) {
        mutableFloatStateOf(activity?.window?.attributes?.screenBrightness?.takeIf { it > 0f } ?: 0.5f)
    }

    // Os detectores leem os valores atuais por aqui. Antes eles eram reiniciados a cada
    // atualização da posição (várias por segundo tocando): o toque simples, que espera o tempo
    // do toque duplo, era perdido, e os controles da tela cheia não voltavam ao tocar no vídeo.
    val posicao by rememberUpdatedState(posicaoMs)
    val duracao by rememberUpdatedState(duracaoMs)
    val estaTocando by rememberUpdatedState(tocando)
    val zoomAtual by rememberUpdatedState(zoom)
    val tocar by rememberUpdatedState(aoTocar)
    val buscar by rememberUpdatedState(aoBuscar)
    val alternarReproducao by rememberUpdatedState(aoAlternarReproducao)
    val alterarZoom by rememberUpdatedState(aoAlterarZoom)
    val toqueSimples = if (aoTocar == null) Modifier else Modifier.pointerInput(ativo) {
        // Com os gestos ligados, o toque simples vem junto do toque duplo, logo abaixo.
        if (!ativo) detectTapGestures(onTap = { tocar?.invoke() })
    }
    val modGestos = if (!ativo) {
        toqueSimples
    } else {
        Modifier
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { tocar?.invoke() },
                    onDoubleTap = { offset ->
                        when (GestosDoPlayerRegras.classificarToqueDuplo(offset.x, size.width.toFloat())) {
                            AcaoToqueDuplo.VOLTAR_10S -> {
                                val alvo = (posicao - 10_000L).coerceAtLeast(0L)
                                buscar(alvo)
                                indicador = "−10 s"
                            }
                            AcaoToqueDuplo.AVANCAR_10S -> {
                                val alvo = (posicao + 10_000L).coerceAtMost(duracao.coerceAtLeast(0L))
                                buscar(alvo)
                                indicador = "+10 s"
                            }
                            AcaoToqueDuplo.ALTERNAR_REPRODUCAO -> {
                                alternarReproducao()
                                indicador = traduz(if (estaTocando) "Pausar" else "Reproduzir")
                            }
                        }
                    },
                )
            }
            .pointerInput(Unit) {
                detectTransformGestures { _, _, zoomChange, _ ->
                    if (abs(zoomChange - 1f) > 0.01f) {
                        val proximo = GestosDoPlayerRegras.calcularZoom(zoomAtual, zoomChange)
                        alterarZoom(proximo)
                        indicador = "${"%.1f".format(proximo)}×"
                    }
                }
            }
            .pointerInput(activity) {
                var acumulouX = 0f
                var acumulouY = 0f
                var ladoEsquerdo = false
                var posicaoInicial = 0L
                detectDragGestures(
                    onDragStart = { start ->
                        acumulouX = 0f
                        acumulouY = 0f
                        ladoEsquerdo = start.x < size.width / 2f
                        posicaoInicial = posicao
                    },
                    onDragEnd = { indicador = null },
                    onDragCancel = { indicador = null },
                ) { change, dragAmount ->
                    change.consume()
                    acumulouX += dragAmount.x
                    acumulouY += dragAmount.y
                    val w = size.width.toFloat()
                    val h = size.height.toFloat()
                    if (abs(acumulouX) > abs(acumulouY) && abs(acumulouX) > 20f) {
                        val alvo = GestosDoPlayerRegras.calcularSeekMs(posicaoInicial, duracao, acumulouX, w)
                        buscar(alvo)
                        indicador = "${alvo / 1000} s"
                    } else if (abs(acumulouY) > 20f) {
                        if (ladoEsquerdo && activity != null) {
                            val novoBrilho = GestosDoPlayerRegras.calcularBrilho(brilhoAtual, dragAmount.y, h)
                            brilhoAtual = novoBrilho
                            val attrs = activity.window.attributes
                            attrs.screenBrightness = novoBrilho
                            activity.window.attributes = attrs
                            indicador = "${traduz("Brilho")} ${(novoBrilho * 100).roundToInt()}%"
                        } else if (!ladoEsquerdo && audio != null) {
                            val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                            val atualVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                            val novoVol = GestosDoPlayerRegras.calcularVolume(atualVol, maxVol, dragAmount.y * 3f, h)
                            if (novoVol != atualVol) {
                                audio.setStreamVolume(AudioManager.STREAM_MUSIC, novoVol, 0)
                            }
                            indicador = "${traduz("Volume")} ${(novoVol * 100 / maxOf(1, maxVol))}%"
                        }
                    }
                }
            }
    }

    Box(modifier = modifier.then(modGestos)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(scaleX = zoom, scaleY = zoom),
            content = conteudo,
        )
        indicador?.let { texto ->
            Text(
                text = texto,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(12.dp)
                    .background(Color(0xB3000000), RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .semantics { contentDescription = texto },
            )
        }
    }
}

@Composable
internal fun BarraDeGestosEOrientacao(
    activity: Activity?,
    gestosAtivos: Boolean,
    aoAlternarGestos: () -> Unit,
    zoom: Float,
    aoResetarZoom: () -> Unit,
    aoVoltar10s: () -> Unit,
    aoAvancar10s: () -> Unit,
) {
    var orientacaoTravada by remember(activity) { mutableStateOf(false) }

    DisposableEffect(activity) {
        onDispose {
            if (orientacaoTravada) {
                activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = aoVoltar10s,
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text("−10 s") }
        OutlinedButton(
            onClick = aoAvancar10s,
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text("+10 s") }
        OutlinedButton(
            onClick = {
                orientacaoTravada = !orientacaoTravada
                activity?.requestedOrientation = if (orientacaoTravada) {
                    ActivityInfo.SCREEN_ORIENTATION_LOCKED
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
            },
            modifier = Modifier.heightIn(min = 48.dp).semantics { selected = orientacaoTravada },
        ) {
            Text(traduz(if (orientacaoTravada) "Destravar orientação" else "Travar orientação"))
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = aoAlternarGestos,
            modifier = Modifier.heightIn(min = 48.dp).semantics { selected = gestosAtivos },
        ) {
            Text(traduz(if (gestosAtivos) "Gestos no vídeo: ligados" else "Gestos no vídeo: desligados"))
        }
        if (zoom > 1.01f) {
            OutlinedButton(
                onClick = aoResetarZoom,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("${traduz("Zoom")} ${"%.1f".format(zoom)}× · ${traduz("Restaurar")}")
            }
        }
    }
}
