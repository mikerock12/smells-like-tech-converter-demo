package br.com.smellsliketech.converter.conversao

import org.json.JSONObject
import java.util.Locale
import kotlin.math.pow

/**
 * "Mesmo volume nas músicas de uma pasta" e o lote por pasta: as regras de
 * packages/converter-core/volume-igual.mjs, conferidas pelos mesmos casos
 * (volume-igual-casos.json). Kotlin puro: os testes rodam no computador.
 */
object VolumeIgual {
    const val GANHO_MAXIMO = 20.0
    /** Quantas vezes o volume é conferido quando o limitador age. */
    const val MEDIDAS_COM_LIMITADOR = 3
    /** Pico real máximo depois do ganho, em dBTP. */
    const val TETO = -1.0
    const val ALVO_PADRAO = -14
    const val SUFIXO = " - mesmo volume"
    const val MAXIMO_DE_ARQUIVOS = 5000
    val ALVOS = linkedMapOf(
        -11 to "Alto (−11 LUFS), para festa e carro",
        -14 to "Padrão dos aplicativos de música (−14 LUFS)",
        -16 to "Suave (−16 LUFS), para fones e fala",
        -18 to "Baixo (−18 LUFS), para músicas com muita variação",
    )
    private val FORMATOS_GRAVADOS = setOf("mp3", "wav", "flac", "aac", "m4a", "ogg", "opus")
    private val BITRATES = listOf(128, 160, 192, 256, 320)
    private val RELATORIO = Regex("""\{[^{}]*"input_i"[^{}]*\}""")

    data class Medida(val lufs: Double, val pico: Double)

    fun alvoValido(alvo: Int): Int = if (alvo in ALVOS) alvo else ALVO_PADRAO
    fun ganho(lufs: Double, alvo: Int): Double = minOf(GANHO_MAXIMO, alvo - lufs)
    fun precisaSegurar(ganho: Double, pico: Double): Boolean = pico + ganho > TETO

    /** O ganho que falta depois de medir com o limitador, pelo que rendeu cada dB acima do teto. */
    fun completar(ganho: Double, antes: Medida, depois: Double, alvo: Int): Double {
        val acimaDoTeto = maxOf(ganho - (TETO - antes.pico), 0.01)
        val rendeu = (1 - (antes.lufs + ganho - depois) / acimaDoTeto).coerceIn(1.0 / 3, 1.0)
        return minOf(GANHO_MAXIMO, ganho + (alvo - depois) / rendeu)
    }

    /** Um ganho só na música inteira, com o limitador só quando os picos passariam do teto. */
    fun filtro(ganho: Double, pico: Double, taxa: Int): String {
        val volume = String.format(Locale.ROOT, "volume=%.2fdB", ganho)
        if (!precisaSegurar(ganho, pico)) return volume
        val limite = String.format(Locale.ROOT, "%.4f", 10.0.pow(TETO / 20))
        return "$volume,aresample=176400,alimiter=limit=$limite:attack=5:release=80:level=disabled:latency=1,aresample=$taxa"
    }

    /** O resumo do loudnorm. Nulo no silêncio; sem relatório, erro. */
    fun ler(log: String): Medida? {
        val achado = RELATORIO.findAll(log).lastOrNull()?.value ?: throw ErroDeConversao("O volume desta música não pôde ser medido.")
        val json = JSONObject(achado)
        fun numero(nome: String) = json.optString(nome).toDoubleOrNull()?.takeIf { it.isFinite() } ?: Double.NEGATIVE_INFINITY
        val lufs = numero("input_i")
        return if (lufs > -70) Medida(lufs, numero("input_tp")) else null
    }

    fun extensao(formato: String, propria: String): String {
        if (formato != "original") return formato
        return propria.removePrefix(".").lowercase().takeIf { it in FORMATOS_GRAVADOS } ?: "m4a"
    }

    /** Um degrau acima da taxa do original, para a nova gravação não perder qualidade. */
    fun taxaDeBits(origemKbps: Double): Int {
        val origem = if (origemKbps > 0) origemKbps else 256.0
        return BITRATES.firstOrNull { it >= origem * 1.15 } ?: 320
    }

    private fun partes(caminho: String) = caminho.split('/', '\\').filter { it.isNotEmpty() }

    /** Arquivo escondido, ou resultado de uma rodada anterior do volume. `dentro` é relativo à pasta escolhida. */
    fun ficaDeFora(dentro: String): Boolean {
        val p = partes(dentro)
        return p.any { it.startsWith(".") } || p.dropLast(1).any { it.lowercase().endsWith(SUFIXO) }
    }

    /** A pasta do arquivo na saída: o nome da pasta escolhida (com o sufixo) e as subpastas dela. */
    fun lugarNaSaida(pasta: String, dentro: String, mesmoVolume: Boolean): String {
        val topo = (partes(pasta).lastOrNull() ?: "Músicas") + if (mesmoVolume) SUFIXO else ""
        return (listOf(topo) + partes(dentro).dropLast(1)).joinToString("/")
    }
}
