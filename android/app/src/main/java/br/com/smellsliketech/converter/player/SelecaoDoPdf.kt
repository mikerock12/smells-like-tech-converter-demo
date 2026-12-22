package br.com.smellsliketech.converter.player

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Um caractere da página do PDF, com a caixa em coordenadas da página normalizadas
 * (0 a 1, origem no canto de cima à esquerda).
 */
internal data class GlifoDoPdf(val t: String, val x: Double, val y: Double, val w: Double, val h: Double)

/** Retângulo do destaque da seleção, nas mesmas coordenadas normalizadas. */
internal data class CaixaDoPdf(val x: Double, val y: Double, val w: Double, val h: Double)

/**
 * Seleção de texto sobre a página do PDF. Espelho de `packages/converter-core/pdf-selecao.mjs`
 * (e do `PdfTextSelection.cs`), conferido por `pdf-selecao-casos.json`.
 */
internal object SelecaoDoPdf {
    private fun espaco(t: String) = t.isNotEmpty() && t.all { it.isWhitespace() }

    fun mesmaLinha(a: GlifoDoPdf, b: GlifoDoPdf): Boolean {
        val altura = max(max(a.h, b.h), 1e-6)
        return abs(a.y + a.h / 2 - (b.y + b.h / 2)) < altura / 2
    }

    fun separador(anterior: GlifoDoPdf, atual: GlifoDoPdf): String {
        if (!mesmaLinha(anterior, atual)) return "\n"
        if (espaco(anterior.t) || espaco(atual.t)) return ""
        val vao = atual.x - (anterior.x + anterior.w)
        return if (vao > max(anterior.h, atual.h) * 0.25) " " else ""
    }

    fun texto(glifos: List<GlifoDoPdf>, inicio: Int, fim: Int): String {
        if (glifos.isEmpty()) return ""
        val a = max(0, min(inicio, fim))
        val b = min(glifos.size - 1, max(inicio, fim))
        val saida = StringBuilder()
        for (i in a..b) {
            if (i > a) saida.append(separador(glifos[i - 1], glifos[i]))
            saida.append(glifos[i].t)
        }
        return saida.toString()
    }

    fun glifoNoPonto(glifos: List<GlifoDoPdf>, x: Double, y: Double): Int {
        var melhor = -1
        var melhorLinha = Double.POSITIVE_INFINITY
        var melhorColuna = Double.POSITIVE_INFINITY
        for ((i, g) in glifos.withIndex()) {
            val dy = if (y < g.y) g.y - y else if (y > g.y + g.h) y - (g.y + g.h) else 0.0
            val dx = if (x < g.x) g.x - x else if (x > g.x + g.w) x - (g.x + g.w) else 0.0
            val linha = floor(dy * 1e6 + 0.5)
            if (linha < melhorLinha || (linha == melhorLinha && dx < melhorColuna)) {
                melhor = i
                melhorLinha = linha
                melhorColuna = dx
            }
        }
        return melhor
    }

    fun palavraEm(glifos: List<GlifoDoPdf>, indice: Int): Pair<Int, Int> {
        if (indice < 0 || indice >= glifos.size) return -1 to -1
        if (espaco(glifos[indice].t)) return indice to indice
        var a = indice
        while (a > 0 && !espaco(glifos[a - 1].t) && separador(glifos[a - 1], glifos[a]).isEmpty()) a--
        var b = indice
        while (b < glifos.size - 1 && !espaco(glifos[b + 1].t) && separador(glifos[b], glifos[b + 1]).isEmpty()) b++
        return a to b
    }

    fun retangulos(glifos: List<GlifoDoPdf>, inicio: Int, fim: Int): List<CaixaDoPdf> {
        if (glifos.isEmpty()) return emptyList()
        val a = max(0, min(inicio, fim))
        val b = min(glifos.size - 1, max(inicio, fim))
        val caixas = mutableListOf<CaixaDoPdf>()
        for (i in a..b) {
            val g = glifos[i]
            val atual = caixas.lastOrNull()
            if (atual != null && i > a && mesmaLinha(glifos[i - 1], g)) {
                val esquerda = min(atual.x, g.x)
                val topo = min(atual.y, g.y)
                caixas[caixas.size - 1] = CaixaDoPdf(esquerda, topo,
                    max(atual.x + atual.w, g.x + g.w) - esquerda, max(atual.y + atual.h, g.y + g.h) - topo)
            } else {
                caixas += CaixaDoPdf(g.x, g.y, g.w, g.h)
            }
        }
        return caixas
    }
}
