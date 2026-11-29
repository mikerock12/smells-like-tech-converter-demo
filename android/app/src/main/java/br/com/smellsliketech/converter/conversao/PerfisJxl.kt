package br.com.smellsliketech.converter.conversao

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/**
 * JPEG XL: os perfis de saída e a conta distância ↔ qualidade da libjxl. Espelho de
 * packages/converter-core/jxl.mjs, conferido por jxl-casos.json.
 */
object PerfisJxl {
    data class Perfil(val id: String, val rotulo: String, val distancia: Double?, val esforco: Int)

    val TODOS = listOf(
        Perfil("qualidade", "Pela qualidade escolhida", null, 7),
        Perfil("sem-perdas", "Sem perdas dos pixels", 0.0, 7),
        Perfil("fidelidade", "Fidelidade máxima", 0.5, 7),
        Perfil("alta", "Alta qualidade", 1.0, 7),
        Perfil("compacto", "Compacto", 2.0, 7),
    )
    /** O JPEG entra inteiro no JXL e volta byte a byte (jxl-coder: Convenience.construct). */
    const val JPEG_REVERSIVEL = "jpeg-reversivel"

    data class Parametros(val perfil: String, val distancia: Double, val qualidade: Double, val esforco: Int, val semPerdas: Boolean, val bits: Int)

    private fun arredondar(v: Double) = floor(v * 1e4 + 0.5) / 1e4

    /** JxlEncoderDistanceFromQuality (libjxl): quality 0–100 → distance. */
    fun distanciaDaQualidade(qualidade: Double): Double {
        val q = (if (qualidade.isFinite()) qualidade else 0.0).coerceIn(0.0, 100.0)
        if (q >= 100) return 0.0
        if (q >= 30) return arredondar(0.1 + (100 - q) * 0.09)
        return arredondar(53.0 / 3000 * q * q - 23.0 / 20 * q + 25)
    }

    fun qualidadeDaDistancia(distancia: Double): Double {
        val d = max(0.0, if (distancia.isFinite()) distancia else 0.0)
        if (d == 0.0) return 100.0
        if (d <= 6.4) return arredondar((100 - (d - 0.1) / 0.09).coerceIn(30.0, 99.9999))
        val a = 53.0 / 3000
        val b = -23.0 / 20
        val c = 25 - d
        val q = (-b - sqrt(max(0.0, b * b - 4 * a * c))) / (2 * a)
        return arredondar(q.coerceIn(0.0, 30.0))
    }

    fun parametros(perfil: String?, qualidade: Double = 90.0, esforco: Int? = null, bits: Int = 8): Parametros {
        val p = TODOS.firstOrNull { it.id == perfil } ?: TODOS[0]
        val q = floor(qualidade + 0.5).toInt().coerceIn(1, 100)
        val distancia = p.distancia ?: distanciaDaQualidade(q.toDouble())
        val e = floor((esforco ?: p.esforco).toDouble() + 0.5).toInt().coerceIn(1, 9)
        return Parametros(p.id, distancia, qualidadeDaDistancia(distancia), e, distancia == 0.0, if (bits == 16) 16 else 8)
    }
}
