package br.com.smellsliketech.converter.figurinhas

import java.text.BreakIterator

/** Uma fala da legenda, em segundos da composição (0 é o primeiro quadro da figurinha). */
data class FalaDaFigurinha(val inicio: Double, val fim: Double, val texto: String)

/**
 * A legenda da figurinha: uma camada de texto cujo conteúdo muda com o tempo. Fonte, cor, tamanho e
 * lugar são os do texto como objeto; aqui ficam só as falas. Kotlin puro, testado na JVM.
 */
object LegendaDaFigurinha {
    const val MAX_FALAS = 60
    const val MAX_LETRAS = 120
    /** Cabe em duas linhas da figurinha no tamanho padrão da legenda. */
    const val LARGURA = 34
    /** Mais curta que isto, a fala pisca na tela sem dar tempo de ler. */
    private const val MINIMO = 0.4

    /** Letras largas (chinês, japonês, coreano) ocupam o lugar de duas. */
    fun largura(texto: String): Int = texto.codePoints().map { if (it in 0x1100..0x11FF || it in 0x2E80..0xD7FF || it in 0xF900..0xFAFF || it in 0xFF00..0xFF60) 2 else 1 }.sum()

    /**
     * O que o reconhecedor devolve pode vir em frases longas demais para uma figurinha: cada uma é
     * dividida em pedaços que cabem na tela, e o tempo é repartido pelo tamanho de cada pedaço.
     */
    fun preparar(falas: List<FalaDaFigurinha>, duracao: Double, maximo: Int = LARGURA): List<FalaDaFigurinha> =
        falas.sortedBy { it.inicio }.let { ordem -> ordem.mapIndexed { i, fala -> fala.copy(fim = minOf(fala.fim, ordem.getOrNull(i + 1)?.inicio ?: fala.fim)) } }.flatMap { fala ->
            val inicio = fala.inicio.coerceAtLeast(0.0)
            val fim = minOf(fala.fim, duracao)
            val texto = fala.texto.replace(Regex("\\s+"), " ").trim()
            if (texto.isEmpty() || !inicio.isFinite() || !fim.isFinite() || fim - inicio < 0.05) return@flatMap emptyList()
            // Pedaços demais para o tempo da fala não dariam para ler: melhor menos pedaços, com mais texto.
            val cabem = maxOf(1, ((fim - inicio) / MINIMO).toInt())
            var pedacos = dividir(texto, maximo)
            var limite = maximo
            while (pedacos.size > cabem) { limite += maximo / 2; pedacos = dividir(texto, limite) }
            val total = pedacos.sumOf { largura(it) }.toDouble()
            var em = inicio
            pedacos.map { pedaco ->
                val ate = em + (fim - inicio) * largura(pedaco) / total
                FalaDaFigurinha(em, ate, pedaco.take(MAX_LETRAS)).also { em = ate }
            }
        }.take(MAX_FALAS)

    private fun dividir(texto: String, maximo: Int): List<String> {
        if (largura(texto) <= maximo) return listOf(texto)
        // Partes parecidas: três linhas cheias e uma palavra solta no fim ficariam feias.
        val alvo = largura(texto).toDouble() / kotlin.math.ceil(largura(texto).toDouble() / maximo)
        val saida = mutableListOf<String>()
        val atual = StringBuilder()
        for (palavra in palavras(texto)) {
            val junto = largura(atual.toString().trimEnd() + palavra.trimEnd().let { if (atual.isEmpty()) it else " $it" })
            if (atual.isNotBlank() && (junto > maximo || largura(atual.toString().trim()) >= alvo)) { saida += atual.toString().trim(); atual.clear() }
            atual.append(palavra)
        }
        if (atual.isNotBlank()) saida += atual.toString().trim()
        return saida
    }

    /** Palavras com o espaço que vem depois; sem espaços (chinês), as quebras permitidas de linha. */
    private fun palavras(texto: String): List<String> {
        val quebras = BreakIterator.getLineInstance().apply { setText(texto) }
        val saida = mutableListOf<String>()
        var de = quebras.first()
        var ate = quebras.next()
        while (ate != BreakIterator.DONE) { saida += texto.substring(de, ate); de = ate; ate = quebras.next() }
        return saida
    }

    fun em(falas: List<FalaDaFigurinha>, tempo: Double): FalaDaFigurinha? = falas.firstOrNull { tempo >= it.inicio && tempo < it.fim }

    /** A fala mais larga: as guias e os atalhos de posição medem a legenda por ela. */
    fun maisLarga(falas: List<FalaDaFigurinha>): String = falas.maxByOrNull { largura(it.texto) }?.texto.orEmpty()

    /** O corte do vídeo começou [segundos] mais tarde: as falas acompanham a cena. */
    fun deslocar(falas: List<FalaDaFigurinha>, segundos: Double): List<FalaDaFigurinha> =
        falas.map { it.copy(inicio = it.inicio - segundos, fim = it.fim - segundos) }

    /** O som toca mais rápido ou mais devagar: as falas também. */
    fun acelerar(falas: List<FalaDaFigurinha>, velocidade: Double): List<FalaDaFigurinha> =
        if (velocidade == 1.0) falas else falas.map { it.copy(inicio = it.inicio / velocidade, fim = it.fim / velocidade) }
}

/** O que dura mais que a figurinha aberta: quem pediu a dublagem e onde o trecho dublado começa no vídeo. */
data class DublagemPedida(val sessao: String, val camada: String?, val desde: Double, val comLegenda: Boolean)
