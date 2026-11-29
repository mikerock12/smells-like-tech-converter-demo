package br.com.smellsliketech.converter.conversao

/**
 * Leitor de GIF (87a/89a) em Kotlin puro: entrega cada quadro já composto na tela inteira, em
 * ARGB sem pré-multiplicar, com a duração de cada um e as repetições do bloco NETSCAPE. Serve ao
 * GIF → JPEG XL animado sem perdas: o gif2JXL da jxl-coder 2.6 aborta com qualidade 100, e o
 * FFmpeg tira os quadros numa taxa fixa, sem os tempos originais.
 *
 * Segue a especificação do GIF89a: LZW de largura variável, quadros entrelaçados, índice
 * transparente e os descartes 0/1 (mantém), 2 (volta ao transparente) e 3 (volta ao anterior).
 * Duração de 0 ou 1 centésimo vira 100 ms, como fazem os navegadores.
 */
internal class LeitorDeGif(private val dados: ByteArray, private val maxPixels: Long = 16L * 1024 * 1024, private val maxQuadros: Int = 2000) {
    var largura = 0
        private set
    var altura = 0
        private set
    /** 0 = repetir sem fim (é o que o NETSCAPE guarda); sem o bloco, toca uma vez (1). */
    var repeticoes = 1
        private set
    private var p = 0

    private fun u8(): Int {
        if (p >= dados.size) throw IllegalArgumentException("GIF incompleto.")
        return dados[p++].toInt() and 255
    }
    private fun u16() = u8() or (u8() shl 8)

    private fun paleta(tamanho: Int) = IntArray(tamanho) { (0xff shl 24) or (u8() shl 16) or (u8() shl 8) or u8() }

    private fun subblocos(): ByteArray {
        val saida = java.io.ByteArrayOutputStream()
        while (true) {
            val n = u8()
            if (n == 0) return saida.toByteArray()
            if (p + n > dados.size) throw IllegalArgumentException("GIF incompleto.")
            saida.write(dados, p, n)
            p += n
        }
    }

    private fun pular() { while (true) { val n = u8(); if (n == 0) return; p += n } }

    /** Decodifica o LZW do GIF em [n] índices de cor. */
    private fun lzw(minimo: Int, bytes: ByteArray, n: Int): ByteArray {
        require(minimo in 1..11) { "GIF com código LZW inválido." }
        val saida = ByteArray(n)
        val limpar = 1 shl minimo
        val fim = limpar + 1
        val prefixo = IntArray(4096)
        val sufixo = ByteArray(4096)
        val pilha = ByteArray(4097)
        var largura = minimo + 1
        var proximo = fim + 1
        var anterior = -1
        var primeiro = 0
        var bits = 0
        var acumulado = 0
        var i = 0
        var escrito = 0
        for (k in 0 until limpar) sufixo[k] = k.toByte()
        while (escrito < n) {
            while (bits < largura) {
                if (i >= bytes.size) return saida // quadro curto: o resto fica no índice 0, como os navegadores
                acumulado = acumulado or ((bytes[i++].toInt() and 255) shl bits)
                bits += 8
            }
            val codigo = acumulado and ((1 shl largura) - 1)
            acumulado = acumulado ushr largura
            bits -= largura
            if (codigo == limpar) { largura = minimo + 1; proximo = fim + 1; anterior = -1; continue }
            if (codigo == fim) break
            if (anterior == -1) {
                if (codigo >= limpar) throw IllegalArgumentException("GIF com LZW inválido.")
                saida[escrito++] = sufixo[codigo]
                anterior = codigo
                primeiro = codigo
                continue
            }
            var topo = 0
            var c = codigo
            if (c >= proximo) {
                if (c > proximo) throw IllegalArgumentException("GIF com LZW inválido.")
                pilha[topo++] = primeiro.toByte()
                c = anterior
            }
            while (c >= limpar) { pilha[topo++] = sufixo[c]; c = prefixo[c] }
            primeiro = sufixo[c].toInt() and 255
            pilha[topo++] = primeiro.toByte()
            if (proximo < 4096) {
                prefixo[proximo] = anterior
                sufixo[proximo] = primeiro.toByte()
                proximo++
                if (proximo == 1 shl largura && largura < 12) largura++
            }
            while (topo > 0 && escrito < n) saida[escrito++] = pilha[--topo]
            anterior = codigo
        }
        return saida
    }

    /** Lê o arquivo e chama [quadro] com cada quadro composto (o vetor é reaproveitado) e a duração em ms. */
    fun ler(quadro: (IntArray, Int) -> Unit): Int {
        p = 0
        val assinatura = String(dados, 0, minOf(6, dados.size), Charsets.US_ASCII)
        require(assinatura == "GIF87a" || assinatura == "GIF89a") { "Não é um GIF." }
        p = 6
        largura = u16()
        altura = u16()
        require(largura in 1..16384 && altura in 1..16384 && largura.toLong() * altura <= maxPixels) { "O limite por imagem é de 16 megapixels." }
        val campos = u8()
        u8() // índice do fundo: os navegadores começam transparentes, e o JXL também
        u8()
        val global = if (campos and 0x80 != 0) paleta(2 shl (campos and 7)) else null
        val tela = IntArray(largura * altura)
        var guardada: IntArray? = null
        var descarte = 0
        var atraso = 0
        var transparente = -1
        var quadros = 0
        var ultimo: IntArray? = null
        while (p < dados.size) {
            when (u8()) {
                0x21 -> when (u8()) {
                    0xF9 -> {
                        val b = subblocos()
                        if (b.size >= 4) {
                            descarte = (b[0].toInt() ushr 2) and 7
                            atraso = (b[1].toInt() and 255) or ((b[2].toInt() and 255) shl 8)
                            transparente = if (b[0].toInt() and 1 != 0) b[3].toInt() and 255 else -1
                        }
                    }
                    0xFF -> {
                        val b = subblocos()
                        if (b.size >= 14 && String(b, 0, 11, Charsets.US_ASCII).let { it == "NETSCAPE2.0" || it == "ANIMEXTS1.0" } && b[11].toInt() == 1)
                            repeticoes = (b[12].toInt() and 255) or ((b[13].toInt() and 255) shl 8)
                    }
                    else -> pular()
                }
                0x2C -> {
                    require(++quadros <= maxQuadros) { "GIF com quadros demais." }
                    // O descarte do quadro anterior vale antes deste.
                    ultimo?.let { anterior -> System.arraycopy(anterior, 0, tela, 0, tela.size) }
                    val x0 = u16()
                    val y0 = u16()
                    val w = u16()
                    val h = u16()
                    val f = u8()
                    val local = if (f and 0x80 != 0) paleta(2 shl (f and 7)) else null
                    val entrelacado = f and 0x40 != 0
                    val cores = local ?: global ?: throw IllegalArgumentException("GIF sem paleta.")
                    val minimo = u8()
                    val indices = lzw(minimo, subblocos(), w * h)
                    if (descarte == 3) guardada = tela.copyOf()
                    val linhas = if (!entrelacado) IntArray(h) { it } else {
                        val ordem = ArrayList<Int>(h)
                        for ((inicio, passo) in listOf(0 to 8, 4 to 8, 2 to 4, 1 to 2)) { var y = inicio; while (y < h) { ordem += y; y += passo } }
                        ordem.toIntArray()
                    }
                    for (linha in 0 until h) {
                        val y = y0 + linhas[linha]
                        if (y !in 0 until altura) continue
                        for (x in 0 until w) {
                            val tx = x0 + x
                            if (tx !in 0 until largura) continue
                            val indice = indices[linha * w + x].toInt() and 255
                            if (indice == transparente || indice >= cores.size) continue
                            tela[y * largura + tx] = cores[indice]
                        }
                    }
                    quadro(tela, if (atraso <= 1) 100 else atraso * 10)
                    // Prepara a tela do próximo quadro conforme o descarte deste.
                    val base = when (descarte) {
                        2 -> tela.copyOf().also { t ->
                            for (y in maxOf(0, y0) until minOf(altura, y0 + h)) for (x in maxOf(0, x0) until minOf(largura, x0 + w)) t[y * largura + x] = 0
                        }
                        3 -> guardada ?: tela.copyOf()
                        else -> tela.copyOf()
                    }
                    ultimo = base
                    descarte = 0
                    atraso = 0
                    transparente = -1
                }
                0x3B -> break
                0x00 -> {}
                else -> throw IllegalArgumentException("GIF com bloco desconhecido.")
            }
        }
        require(quadros > 0) { "GIF sem quadros." }
        return quadros
    }
}
