package br.com.smellsliketech.converter.dublagem

import android.content.Context

/**
 * Porcentagem e tempo restante: cada etapa pesa os segundos que deve levar, a barra só avança e o
 * ritmo medido neste aparelho fica guardado para a próxima estimativa.
 */
class RelogioDaDublagem(contexto: Context, private val catalogo: CatalogoDaDublagem, private val avisar: (String, Int, Int) -> Unit = { _, _, _ -> }) {
    private class Etapa(val nome: String, var segundos: Double)
    private val ritmos = contexto.applicationContext.getSharedPreferences("dublagem-ritmos", Context.MODE_PRIVATE)
    private val plano = mutableListOf<Etapa>()
    private var atual = ""
    private var de = 0.0
    private var inicio = 0L
    private var topo = 0.0

    fun ritmo(etapa: String): Double = ritmos.getFloat(etapa, 0f).toDouble().takeIf { it > 0 && it < 1000 } ?: (catalogo.ritmoDe(etapa) * FOLGA)

    /** Falas em uns 60% do tempo, uma a cada 4 segundos, como nos outros aplicativos. */
    fun estimar(segundos: Double, modelo: String): Int = (15 + segundos * (ritmo("separacao") + 0.6 * ritmo("escuta") + ritmo("mistura") + 0.6 * ritmo(modelo)) +
        segundos * 0.6 / 4 * ritmo("traducao")).toInt()

    fun planejar(etapa: String, segundos: Double) {
        val s = maxOf(0.5, segundos)
        plano.firstOrNull { it.nome == etapa }?.let { it.segundos = s } ?: plano.add(Etapa(etapa, s))
    }

    fun comecar(etapa: String, feito: Double = 0.0) { atual = etapa; de = feito; inicio = System.nanoTime() }
    private fun passou() = (System.nanoTime() - inicio) / 1e9

    fun relatar(fracao: Double, texto: String) {
        val f = fracao.coerceIn(0.0, 1.0)
        val i = plano.indexOfFirst { it.nome == atual }.coerceAtLeast(0)
        val agora = plano[i].segundos
        val feito = f - de
        // Com um pedaço feito, vale a velocidade observada; antes disso, a prevista.
        val falta = if (feito > 0.03 && passou() > 3) passou() / feito * (1 - f) else agora * (1 - f)
        topo = maxOf(topo, minOf(0.99, (plano.take(i).sumOf { it.segundos } + agora * f) / plano.sumOf { it.segundos }))
        avisar(texto, (topo * 100).toInt(), maxOf(1, (falta + plano.drop(i + 1).sumOf { it.segundos }).toInt()))
    }

    fun medir(etapa: String, unidades: Double) {
        if (de > 0 || unidades < 1) return
        val medido = (passou() / unidades).toFloat()
        val antigo = ritmos.getFloat(etapa, 0f)
        ritmos.edit().putFloat(etapa, if (antigo > 0) (antigo + medido) / 2 else medido).apply()
    }

    /** O catálogo guarda o ritmo de um PC; o celular começa com esta margem até medir o próprio. */
    private companion object { const val FOLGA = 1.5 }
}
