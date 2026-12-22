package br.com.smellsliketech.converter.player

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Enquadramento e zoom das imagens no SLT Player. Espelho de packages/converter-core/player-zoom.mjs
 * (e do PlayerImageZoom.cs), conferido por player-zoom-casos.json.
 */
internal object ZoomDaImagem {
    const val MINIMO = 0.05
    const val MAXIMO = 16.0
    const val PASSO_DA_RODA = 1.15

    /** Escala que faz a imagem caber inteira na caixa, considerando o giro de 90° ou 270°. */
    fun encaixe(caixaL: Double, caixaA: Double, imagemL: Double, imagemA: Double, rotacao: Double = 0.0, ampliar: Boolean = false): Double {
        if (!(caixaL > 0 && caixaA > 0 && imagemL > 0 && imagemA > 0)) return 1.0
        val girada = abs(rotacao.roundToLong()) % 180 == 90L
        val l = if (girada) imagemA else imagemL
        val a = if (girada) imagemL else imagemA
        val escala = min(caixaL / l, caixaA / a)
        return if (ampliar) escala else min(1.0, escala)
    }

    /** Fator de um giro da roda: passos positivos aproximam (até 5 passos por evento). */
    fun fatorDaRoda(passos: Double): Double =
        if (!passos.isFinite() || passos == 0.0) 1.0 else PASSO_DA_RODA.pow(passos.coerceIn(-5.0, 5.0))

    data class Estado(val zoom: Double, val panX: Double, val panY: Double)

    /** Zoom em torno de um ponto (cursor ou pinça); pan e ponto medidos a partir do centro, em pixels de tela. */
    fun noPonto(zoom: Double, panX: Double, panY: Double, pontoX: Double, pontoY: Double, fator: Double,
        minimo: Double = MINIMO, maximo: Double = MAXIMO): Estado {
        val novo = (zoom * fator).coerceIn(minimo, maximo)
        if (novo <= 1) return Estado(novo, 0.0, 0.0)
        val razao = novo / zoom
        return Estado(novo, pontoX - (pontoX - panX) * razao, pontoY - (pontoY - panY) * razao)
    }
}
