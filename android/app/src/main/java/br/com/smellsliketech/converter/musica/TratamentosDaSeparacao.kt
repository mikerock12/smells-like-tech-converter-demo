package br.com.smellsliketech.converter.musica

import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Os tratamentos novos sobre WAV float32 em fluxo (a música não precisa caber na memória do
 * celular): refino dos agudos das faixas (Wiener do núcleo) e
 * o restaurador de áudio v4 (diagnóstico, medição, plano e a cadeia do núcleo, sobre o arquivo
 * inteiro). Mesmas regras do site e do Windows.
 */
object TratamentosDaSeparacao {
    private const val BLOCO = 1 shl 15

    /**
     * [depois]: as medidas do resultado, no volume final; [ganhoFinalDb]: o ganho do fim; [medida] e
     * [medidaDepois]: a medição da cadeia; [relatorioPre]/[relatorioPos]: o que cada metade fez.
     */
    data class Restaurado(val plano: RestauradorDeAudio.Plano, val diagnostico: Map<String, Double>, val estatisticas: FloatArray?,
                          val depois: Map<String, Double> = diagnostico, val ganhoFinalDb: Double = 0.0,
                          val medida: Map<String, Double>? = null, val medidaDepois: Map<String, Double>? = null,
                          val relatorioPre: Map<String, Double>? = null, val relatorioPos: Map<String, Double>? = null,
                          val segundosDoApollo: Double? = null)

    /** Só o diagnóstico de um WAV (o do resultado). */
    fun diagnosticar(wav: File): Map<String, Double> = FonteWav(wav).use { fonte ->
        val e = NucleoNativo.plano(BLOCO)
        val d = NucleoNativo.plano(BLOCO)
        val esquerda = FloatArray(BLOCO)
        val direita = FloatArray(BLOCO)
        NucleoNativo.Analisador(taxaDoWav(wav)).use { analisador ->
            var i = 0L
            while (i < fonte.quadros) {
                val n = minOf(BLOCO.toLong(), fonte.quadros - i).toInt()
                fonte.copiar(0, i, n, esquerda)
                fonte.copiar(1, i, n, direita)
                e.asFloatBuffer().put(esquerda, 0, n)
                d.asFloatBuffer().put(direita, 0, n)
                analisador.alimentar(n, e, if (fonte.canais > 1) d else null)
                i += n
            }
            analisador.resultado()
        }
    }

    /** Refina os agudos de faixas separadas (mesma duração, estéreo), trocando os arquivos. */
    fun refinarAgudos(faixas: List<File>, taxa: Int) {
        if (faixas.size < 2) return
        val temporarios = faixas.map { File(it.path + ".refinando") }
        val fontes = faixas.map { FonteWav(it) }
        try {
            val quadros = fontes.minOf { it.quadros }
            NucleoNativo.RefinadorDeAgudos(taxa, faixas.size).use { refinador ->
                val atraso = refinador.latencia
                val escritores = temporarios.map { EscritorDeWav(it, 2, taxa) }
                try {
                    val planar = NucleoNativo.plano(BLOCO * 2 * faixas.size)
                    val canal = FloatArray(BLOCO)
                    val esquerda = FloatArray(BLOCO)
                    val direita = FloatArray(BLOCO)
                    val total = quadros + atraso
                    var inicio = 0L
                    while (inicio < total) {
                        val n = minOf(BLOCO.toLong(), total - inicio).toInt()
                        val floats = planar.asFloatBuffer()
                        for (f in faixas.indices) for (c in 0..1) {
                            if (inicio < quadros) fontes[f].copiar(c, inicio, n, canal) else canal.fill(0f, 0, n)
                            floats.position((f * 2 + c) * n)
                            floats.put(canal, 0, n)
                        }
                        refinador.processar(planar, n)
                        val de = maxOf(0L, atraso - inicio).toInt()
                        val quantos = minOf((n - de).toLong(), quadros - (inicio + de - atraso)).toInt()
                        if (quantos > 0) for (f in faixas.indices) {
                            val saida = planar.asFloatBuffer()
                            saida.position((f * 2) * n + de); saida.get(esquerda, 0, quantos)
                            saida.position((f * 2 + 1) * n + de); saida.get(direita, 0, quantos)
                            escritores[f].escreverCanais(listOf(esquerda, direita), quantos)
                        }
                        inicio += n
                    }
                } finally {
                    escritores.forEach { it.close() }
                }
            }
        } finally {
            fontes.forEach { it.close() }
        }
        faixas.forEachIndexed { i, f -> check(temporarios[i].renameTo(f.also { it.delete() })) { "Não foi possível trocar a faixa refinada." } }
    }

    internal fun taxaDoWav(wav: File): Int {
        // readNBytes só existe a partir do Android 13: lê o cabeçalho com read.
        val h = wav.inputStream().use { entrada ->
            val b = ByteArray(4096)
            var n = 0
            while (n < b.size) { val r = entrada.read(b, n, b.size - n); if (r < 0) break; n += r }
            b.copyOf(n)
        }
        val b = java.nio.ByteBuffer.wrap(h).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        var p = 12
        while (p + 8 <= h.size) {
            val id = String(h, p, 4, Charsets.US_ASCII)
            val tamanho = b.getInt(p + 4)
            if (id == "fmt ") return b.getInt(p + 12)
            p += 8 + tamanho + (tamanho and 1)
        }
        error("WAV sem cabeçalho de formato.")
    }

    /** Mais que isso não cabe com folga na memória do celular de uma vez (a cadeia do v4 pega o arquivo todo). */
    const val MINUTOS_MAXIMOS = 40

    /**
     * Restaurador v4 sobre um WAV float32: diagnóstico e medição → plano → reparo em fluxo
     * (estalos, brilho, transientes) → cadeia pre → [apollo] → cadeia post, com a conferência
     * antes de devolver. [apollo]: com o plano pedindo a IA, recebe o plano, o WAV limpo (mesma
     * taxa e canais) e um progresso de 0 a 1, e devolve o WAV do Apollo com a mesma duração.
     * [nivelar]: iguala o RMS ao do original no fim (A/B do Estúdio de Música).
     */
    suspend fun restaurar(wav: File, saida: File, opcoes: RestauradorDeAudio.Opcoes, nivelar: Boolean, trabalho: Job?,
                          progresso: (String, Double) -> Unit,
                          apollo: (suspend (RestauradorDeAudio.Plano, File, (Double) -> Unit) -> File)? = null): Restaurado {
        check(NucleoNativo.temCadeia) { "O restaurador precisa do núcleo de áudio nativo 1.5." }
        val taxa = taxaDoWav(wav)
        val (e, d, quadros, canais) = lerTudo(wav, trabalho)
        check(quadros <= MINUTOS_MAXIMOS * 60L * taxa) { "No celular, a restauração aceita até $MINUTOS_MAXIMOS minutos. Para áudios maiores, use o aplicativo do Windows." }
        val (diagnostico, perfil) = diagnosticarBuffers(e, d, quadros, taxa, trabalho) { f -> progresso("Analisando a qualidade", 0.15 * f) }
        val medida = NucleoNativo.medirAudio(taxa, e, d, quadros)
        val plano = RestauradorDeAudio.planejar(diagnostico, opcoes, medida)
        if (plano.semMudanca) {
            wav.copyTo(saida, overwrite = true)
            return Restaurado(plano, diagnostico, null, medida = medida, medidaDepois = medida)
        }
        var estatisticas: FloatArray? = null
        if (plano.reparo) estatisticas = repararBuffers(e, d, quadros, taxa, plano.parametros, perfil, trabalho) { f -> progresso("Tirando estalos", 0.15 + 0.1 * f) }
        trabalho?.ensureActive()
        progresso("Zumbido, recorte e ruído", 0.25)
        val relatorioPre = NucleoNativo.cadeia("pre", taxa, e, d, quadros, plano.cadeia.pre)
        var segundosDoApollo: Double? = null
        var eFinal = e
        var dFinal = d
        if (plano.ia != null && apollo != null) {
            val limpo = File(saida.path + ".limpo.wav")
            escreverTudo(limpo, e, d, quadros, taxa)
            val inicio = System.nanoTime()
            val doApollo = apollo(plano, limpo) { f ->
                // Item 1: o "faltam" pelo ritmo medido aqui.
                val passado = (System.nanoTime() - inicio) / 1e9
                val faltam = if (f > 0.02) passado * (1 - f) / f else Double.NaN
                val texto = if (faltam.isFinite()) "Reparando a compressão (Apollo) · faltam ~${if (faltam < 90) "${faltam.toInt()} s" else "${(faltam / 60).toInt()} min"}" else "Reparando a compressão (Apollo)"
                progresso(texto, 0.35 + 0.55 * f)
            }
            segundosDoApollo = (System.nanoTime() - inicio) / 1e9
            limpo.delete()
            val lido = lerTudo(doApollo, trabalho)
            check(lido.quadros == quadros && lido.canais == canais) { "A duração do áudio restaurado pelo Apollo não confere." }
            eFinal = lido.esquerda
            dFinal = lido.direita
        }
        trabalho?.ensureActive()
        progresso("Timbre e volume", 0.92)
        val relatorioPos = NucleoNativo.cadeia("pos", taxa, eFinal, dFinal, quadros, plano.cadeia.pos)
        var ganhoDb = relatorioPos["ganhoDb"] ?: 0.0
        conferirAmostras(eFinal, dFinal, quadros)
        if (nivelar) ganhoDb += nivelarAoOriginal(diagnostico, eFinal, dFinal, quadros)
        val (depois, _) = diagnosticarBuffers(eFinal, dFinal, quadros, taxa, trabalho) {}
        // Item 12: nada de devolver um arquivo quase mudo no lugar do áudio.
        check(!RestauradorDeAudio.saidaQuaseSilenciosa(diagnostico["rmsDb"] ?: Double.NaN, depois["rmsDb"] ?: Double.NaN)) { RestauradorDeAudio.textoDoAviso("saida_quase_silenciosa") }
        val medidaDepois = NucleoNativo.medirAudio(taxa, eFinal, dFinal, quadros)
        escreverTudo(saida, eFinal, dFinal, quadros, taxa)
        return Restaurado(plano, diagnostico, estatisticas, depois, ganhoDb, medida, medidaDepois, relatorioPre, relatorioPos, segundosDoApollo)
    }

    private data class Audio(val esquerda: ByteBuffer, val direita: ByteBuffer?, val quadros: Int, val canais: Int)

    /** Um trecho de [buffer] a partir do quadro [inicio], na ordem nativa (o núcleo lê dali). */
    private fun trecho(buffer: ByteBuffer, inicio: Int): ByteBuffer =
        buffer.duplicate().order(ByteOrder.nativeOrder()).also { it.position(inicio * Float.SIZE_BYTES) }

    /** O WAV inteiro em buffers diretos (fora do heap do Java; mono: direita nula). */
    private fun lerTudo(wav: File, trabalho: Job?): Audio = FonteWav(wav).use { fonte ->
        check(fonte.quadros in 1..(Int.MAX_VALUE / Float.SIZE_BYTES).toLong()) { "O arquivo não tem áudio ou é longo demais." }
        val n = fonte.quadros.toInt()
        val e = NucleoNativo.plano(n)
        val d = if (fonte.canais > 1) NucleoNativo.plano(n) else null
        val bloco = FloatArray(BLOCO)
        var i = 0
        while (i < n) {
            trabalho?.ensureActive()
            val q = minOf(BLOCO, n - i)
            fonte.copiar(0, i.toLong(), q, bloco)
            e.asFloatBuffer().apply { position(i) }.put(bloco, 0, q)
            if (d != null) { fonte.copiar(1, i.toLong(), q, bloco); d.asFloatBuffer().apply { position(i) }.put(bloco, 0, q) }
            i += q
        }
        Audio(e, d, n, fonte.canais.coerceAtMost(2))
    }

    private fun escreverTudo(wav: File, e: ByteBuffer, d: ByteBuffer?, quadros: Int, taxa: Int) {
        EscritorDeWav(wav, if (d != null) 2 else 1, taxa).use { escritor ->
            val l = FloatArray(BLOCO)
            val r = FloatArray(BLOCO)
            var i = 0
            while (i < quadros) {
                val q = minOf(BLOCO, quadros - i)
                e.asFloatBuffer().apply { position(i) }.get(l, 0, q)
                if (d != null) d.asFloatBuffer().apply { position(i) }.get(r, 0, q)
                escritor.escreverCanais(if (d != null) listOf(l, r) else listOf(l), q)
                i += q
            }
        }
    }

    private fun diagnosticarBuffers(e: ByteBuffer, d: ByteBuffer?, quadros: Int, taxa: Int, trabalho: Job?, progresso: (Double) -> Unit): Pair<Map<String, Double>, FloatArray> =
        NucleoNativo.Analisador(taxa).use { analisador ->
            var i = 0
            while (i < quadros) {
                trabalho?.ensureActive()
                val q = minOf(BLOCO, quadros - i)
                analisador.alimentar(q, trecho(e, i), d?.let { trecho(it, i) })
                i += q
                progresso(i.toDouble() / quadros)
            }
            analisador.resultado() to analisador.perfil()
        }

    /** O reparo em fluxo sobre os buffers, no lugar, com a latência descontada. */
    private fun repararBuffers(e: ByteBuffer, d: ByteBuffer?, quadros: Int, taxa: Int, parametros: Map<String, Double>, perfil: FloatArray, trabalho: Job?,
                               progresso: (Double) -> Unit): FloatArray = NucleoNativo.Reparo(taxa, parametros, perfil).use { reparo ->
        val atraso = reparo.latencia
        val be = NucleoNativo.plano(BLOCO)
        val bd = NucleoNativo.plano(BLOCO)
        val l = FloatArray(BLOCO)
        val r = FloatArray(BLOCO)
        // A saída atrasada volta para o mesmo buffer: o que já foi lido não é lido de novo.
        val total = quadros + atraso
        var inicio = 0
        while (inicio < total) {
            trabalho?.ensureActive()
            val n = minOf(BLOCO, total - inicio)
            val tem = (quadros - inicio).coerceIn(0, n)
            l.fill(0f, 0, n); r.fill(0f, 0, n)
            if (tem > 0) { e.asFloatBuffer().apply { position(inicio) }.get(l, 0, tem); d?.asFloatBuffer()?.apply { position(inicio) }?.get(r, 0, tem) }
            be.asFloatBuffer().put(l, 0, n)
            bd.asFloatBuffer().put(r, 0, n)
            reparo.processar(n, be, if (d != null) bd else null)
            be.asFloatBuffer().get(l, 0, n)
            bd.asFloatBuffer().get(r, 0, n)
            val de = inicio - atraso
            val primeiro = maxOf(0, -de)
            val ultimo = minOf(n, quadros - de)
            if (ultimo > primeiro) {
                e.asFloatBuffer().apply { position(de + primeiro) }.put(l, primeiro, ultimo - primeiro)
                d?.asFloatBuffer()?.apply { position(de + primeiro) }?.put(r, primeiro, ultimo - primeiro)
            }
            inicio += n
            progresso(minOf(1.0, inicio.toDouble() / total))
        }
        reparo.estatisticas()
    }

    private fun conferirAmostras(e: ByteBuffer, d: ByteBuffer?, quadros: Int) {
        val fe = e.asFloatBuffer()
        val fd = d?.asFloatBuffer()
        for (i in 0 until quadros) check(fe[i].isFinite() && (fd == null || fd[i].isFinite())) { "A restauração produziu amostras inválidas; o original não foi alterado." }
    }

    /** A/B do estúdio: o RMS do original (de −6 a +12 dB), sem passar de −1 dBFS de pico. Devolve o ganho em dB. */
    private fun nivelarAoOriginal(original: Map<String, Double>, e: ByteBuffer, d: ByteBuffer?, quadros: Int): Double {
        val fe = e.asFloatBuffer()
        val fd = d?.asFloatBuffer()
        var energia = 0.0
        var pico = 0.0
        for (i in 0 until quadros) {
            energia += fe[i] * fe[i].toDouble(); pico = maxOf(pico, abs(fe[i]).toDouble())
            if (fd != null) { energia += fd[i] * fd[i].toDouble(); pico = maxOf(pico, abs(fd[i]).toDouble()) }
        }
        val rms = sqrt(energia / (quadros * (if (fd != null) 2 else 1)))
        val alvo = 10.0.pow((original["rmsDb"] ?: Double.NaN) / 20)
        if (!(rms > 0) || !alvo.isFinite()) return 0.0
        var ganho = (alvo / rms).coerceIn(0.5, 4.0)
        if (ganho > 1 && pico > 0) ganho = maxOf(1.0, minOf(ganho, 0.8912509381337456 / pico))
        if (abs(ganho - 1) < 1e-4) return 0.0
        for (i in 0 until quadros) { fe.put(i, (fe[i] * ganho).toFloat()); fd?.put(i, (fd[i] * ganho).toFloat()) }
        return 20 * kotlin.math.log10(ganho)
    }
}