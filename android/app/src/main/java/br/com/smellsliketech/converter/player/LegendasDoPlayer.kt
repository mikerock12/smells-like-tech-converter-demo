package br.com.smellsliketech.converter.player

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import br.com.smellsliketech.converter.conversao.ffmpeg.Ffmpeg
import java.io.IOException
import java.nio.ByteBuffer
import java.text.Normalizer
import kotlin.math.roundToLong

/** Uma fala da legenda, em microssegundos. */
data class Fala(val inicio: Long, val fim: Long, val texto: String)

/** Ajuste da trilha: atraso em microssegundos e escala dos tempos (1 = sem mudança). */
data class AjusteDaLegenda(val atraso: Long = 0, val escala: Double = 1.0) {
    fun aplicar(origem: Long) = (origem * escala).roundToLong() + atraso
    fun reverter(mostrado: Long) = ((mostrado - atraso) / escala).roundToLong()
}

/** Trilha aberta: nome, formato de origem (1 SRT, 2 VTT, 3 ASS, 4 TTML) e falas. */
data class TrilhaDeLegenda(val nome: String, val formato: Int, val falas: List<Fala>, val ajuste: AjusteDaLegenda = AjusteDaLegenda())

/** Trilha de legenda dentro do vídeo. `texto` é falso para PGS/VobSub (imagens, sem OCR). */
data class LegendaEmbutida(val ordem: Int, val codec: String, val idioma: String?, val texto: Boolean, val faixaMp4: Int = -1)

class ErroDeLegenda(mensagem: String) : Exception(mensagem)

/**
 * Regras das legendas do Player Android, as mesmas da web e do Windows: leitura e escrita pelo
 * núcleo Rust (`subtitles.rs`), dividir, unir, conferir tempos e buscar. O vídeo nunca é alterado.
 */
internal object Legendas {
    const val LIMITE_BYTES = 4 * 1024 * 1024
    const val LIMITE_FALAS = 12_000
    const val LIMITE_TEXTO = 16_384
    const val TEMPO_MAXIMO = 3_600_000_000_000L - 1000

    fun ler(ferramentas: FerramentasDeTexto, nome: String, bytes: ByteArray, codificacao: Int = 0): TrilhaDeLegenda {
        if (bytes.size > LIMITE_BYTES) throw ErroDeLegenda("Legendas externas têm limite de 4 MiB por trilha.")
        val (estado, lida) = ferramentas.legendas(bytes, codificacao)
        if (estado == FerramentasDeTexto.LIMITE) throw ErroDeLegenda("A trilha ultrapassa 12.000 legendas.")
        if (lida == null || lida.second.isEmpty()) throw ErroDeLegenda("Nenhuma legenda SRT, WebVTT, ASS ou TTML válida nesta codificação.")
        return TrilhaDeLegenda(nome, lida.first, lida.second)
    }

    fun escrever(ferramentas: FerramentasDeTexto, trilha: TrilhaDeLegenda, formato: Int): String {
        val ajustadas = trilha.falas.map { it.copy(inicio = trilha.ajuste.aplicar(it.inicio), fim = trilha.ajuste.aplicar(it.fim)) }
            .filter { it.fim > 0 }.map { it.copy(inicio = it.inicio.coerceAtLeast(0)) }
        if (ajustadas.isEmpty()) throw ErroDeLegenda("O ajuste de tempo deixou a trilha sem trechos exportáveis.")
        return ferramentas.escreverLegendas(ajustadas, formato) ?: throw ErroDeLegenda(
            if (formato == FerramentasDeTexto.ASS) "O ASS não representa este texto: retire as chaves { } ou exporte em SRT ou VTT."
            else "Informe texto para o trecho, sem linhas em branco entre as falas.")
    }

    /** Falas visíveis no instante da mídia (microssegundos), no máximo seis. */
    fun ativas(trilha: TrilhaDeLegenda?, tempo: Long): List<Fala> {
        if (trilha == null) return emptyList()
        val origem = trilha.ajuste.reverter(tempo)
        val visiveis = ArrayList<Fala>()
        for (fala in trilha.falas) {
            if (fala.inicio > origem || visiveis.size == 6) break
            if (fala.fim > origem) visiveis += fala
        }
        return visiveis
    }

    private fun conferir(fala: Fala): Fala {
        if (fala.inicio < 0 || fala.fim <= fala.inicio || fala.fim > TEMPO_MAXIMO)
            throw ErroDeLegenda("Informe um início não negativo e um fim depois do início.")
        val texto = fala.texto.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (texto.isEmpty() || texto.length > LIMITE_TEXTO || texto.split('\n').any { it.isBlank() })
            throw ErroDeLegenda("Informe texto para o trecho, sem linhas em branco entre as falas.")
        return fala.copy(texto = texto)
    }

    /** Troca a fala `indice`; com `dividirEm`, divide no instante e no cursor do texto. Devolve as falas e a selecionada. */
    fun alterar(falas: List<Fala>, indice: Int, fala: Fala, dividirEm: Long? = null, cursor: Int = 0): Pair<List<Fala>, Int> {
        if (indice !in falas.indices) throw ErroDeLegenda("Selecione um trecho da legenda.")
        val partes = if (dividirEm != null) {
            val corte = cursor.coerceIn(0, fala.texto.length)
            if (fala.texto.take(corte).isBlank() || fala.texto.drop(corte).isBlank())
                throw ErroDeLegenda("Posicione o cursor entre as duas partes do texto antes de dividir.")
            listOf(conferir(fala.copy(fim = dividirEm, texto = fala.texto.take(corte))), conferir(fala.copy(inicio = dividirEm, texto = fala.texto.drop(corte))))
        } else listOf(conferir(fala))
        val novas = falas.toMutableList().apply { removeAt(indice); addAll(indice, partes) }
        if (novas.size > LIMITE_FALAS) throw ErroDeLegenda("A trilha ultrapassa 12.000 legendas.")
        val ordenadas = novas.sortedBy { it.inicio }
        return ordenadas to ordenadas.indexOf(partes[0])
    }

    fun unir(falas: List<Fala>, indice: Int): Pair<List<Fala>, Int> {
        if (indice < 0 || indice + 1 >= falas.size) throw ErroDeLegenda("Selecione um trecho com uma legenda seguinte.")
        val (a, b) = falas[indice] to falas[indice + 1]
        val unida = conferir(Fala(a.inicio, maxOf(a.fim, b.fim), a.texto + "\n" + b.texto))
        return falas.toMutableList().apply { subList(indice, indice + 2).clear(); add(indice, unida) } to indice
    }

    fun buscar(falas: List<Fala>, consulta: String): List<Int> {
        val termo = dobrar(consulta.trim())
        if (termo.isEmpty()) return falas.indices.toList()
        return falas.indices.filter { termo in dobrar(falas[it].texto) }
    }

    private fun dobrar(texto: String) =
        Normalizer.normalize(texto, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()

    fun relogio(us: Long): String {
        val ms = us.coerceAtLeast(0) / 1000
        return "%d:%02d:%02d.%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
    }

    /** Lê `h:mm:ss.mmm`, `mm:ss.mmm` ou segundos, com ponto ou vírgula. */
    fun lerTempo(valor: String): Long? {
        val partes = valor.trim().replace(',', '.').split(':')
        if (partes.size !in 1..3 || partes.any { it.isEmpty() }) return null
        val segundos = partes.last().toBigDecimalOrNull()?.takeIf { it.signum() >= 0 && partes.last().all { c -> c.isDigit() || c == '.' } } ?: return null
        if (partes.size > 1 && segundos >= 60.toBigDecimal()) return null
        var total = segundos
        var escala = 60
        for (i in partes.size - 2 downTo 0) {
            val unidade = partes[i].takeIf { p -> p.all(Char::isDigit) }?.toIntOrNull() ?: return null
            if (i > 0 && unidade >= 60) return null
            total += (unidade.toLong() * escala).toBigDecimal()
            escala *= 60
        }
        val us = total.multiply(1_000_000.toBigDecimal()).setScale(0, java.math.RoundingMode.HALF_UP).toLong()
        return us.takeIf { it <= TEMPO_MAXIMO }
    }

    /**
     * Converte amostras tx3g (MP4/MOV) em falas: cada amostra vale até a seguinte, e amostras
     * vazias só encerram a anterior. O texto vem depois de um tamanho de 16 bits.
     */
    fun deTx3g(amostras: List<Pair<Long, ByteArray>>, duracao: Long): List<Fala> {
        val falas = ArrayList<Fala>()
        for ((indice, amostra) in amostras.withIndex()) {
            val (tempo, dados) = amostra
            if (dados.size < 2) continue
            val tamanho = ((dados[0].toInt() and 0xff) shl 8) or (dados[1].toInt() and 0xff)
            if (tamanho == 0 || tamanho > dados.size - 2) continue
            val texto = String(dados, 2, tamanho, Charsets.UTF_8).replace("\r\n", "\n").replace('\r', '\n').trim()
            val fim = amostras.getOrNull(indice + 1)?.first ?: duracao
            if (texto.isNotEmpty() && fim > tempo) falas += Fala(tempo, fim, texto)
            if (falas.size == LIMITE_FALAS) break
        }
        return falas
    }
}

/**
 * Legendas dentro do arquivo. MP4/MOV/3GP vêm do `MediaExtractor` (tx3g) sem copiar o vídeo;
 * Matroska/WebM vêm do FFmpeg do app, que lê o arquivo por pipe e devolve SRT ou ASS.
 */
internal object LegendasEmbutidas {
    private val CODECS_DE_TEXTO = setOf("subrip", "srt", "ass", "ssa", "webvtt", "mov_text", "text", "ttml")

    suspend fun listar(context: Context, uri: Uri, nome: String): List<LegendaEmbutida> =
        if (matroska(nome)) listarMatroska(context, uri) else listarMp4(context, uri)

    suspend fun extrair(context: Context, uri: Uri, trilha: LegendaEmbutida, ferramentas: FerramentasDeTexto, nome: String): TrilhaDeLegenda {
        if (!trilha.texto) throw ErroDeLegenda("Legendas em imagem (PGS/VobSub) não viram texto sem OCR.")
        if (trilha.faixaMp4 >= 0) return extrairMp4(context, uri, trilha.faixaMp4, nome)
        return extrairMatroska(context, uri, trilha, ferramentas, nome)
    }

    private fun matroska(nome: String) = nome.substringAfterLast('.', "").lowercase() in setOf("mkv", "mka", "webm", "mk3d")

    private fun listarMp4(context: Context, uri: Uri): List<LegendaEmbutida> {
        val extrator = MediaExtractor()
        try {
            extrator.setDataSource(context, uri, null)
            val lista = ArrayList<LegendaEmbutida>()
            for (faixa in 0 until extrator.trackCount) {
                val formato = extrator.getTrackFormat(faixa)
                val tipo = formato.getString(MediaFormat.KEY_MIME).orEmpty()
                if (tipo == "text/3gpp" || tipo == "text/3gpp-tt" || tipo == "text/vtt" || tipo == "application/x-subrip") {
                    val idioma = if (formato.containsKey(MediaFormat.KEY_LANGUAGE)) formato.getString(MediaFormat.KEY_LANGUAGE) else null
                    lista += LegendaEmbutida(lista.size, tipo, idioma, tipo.startsWith("text/3gpp"), faixa)
                }
            }
            return lista
        } catch (_: IOException) {
            return emptyList()
        } catch (_: IllegalArgumentException) {
            return emptyList()
        } finally {
            extrator.release()
        }
    }

    private fun extrairMp4(context: Context, uri: Uri, faixa: Int, nome: String): TrilhaDeLegenda {
        val extrator = MediaExtractor()
        try {
            extrator.setDataSource(context, uri, null)
            val formato = extrator.getTrackFormat(faixa)
            val duracao = if (formato.containsKey(MediaFormat.KEY_DURATION)) formato.getLong(MediaFormat.KEY_DURATION) else Legendas.TEMPO_MAXIMO
            extrator.selectTrack(faixa)
            val amostras = ArrayList<Pair<Long, ByteArray>>()
            val buffer = ByteBuffer.allocate(64 * 1024)
            var total = 0L
            while (amostras.size <= Legendas.LIMITE_FALAS * 2) {
                buffer.clear()
                val lidos = extrator.readSampleData(buffer, 0)
                if (lidos < 0) break
                total += lidos
                if (total > Legendas.LIMITE_BYTES) throw ErroDeLegenda("Legendas externas têm limite de 4 MiB por trilha.")
                amostras += extrator.sampleTime to ByteArray(lidos).also { buffer.get(it, 0, lidos) }
                extrator.advance()
            }
            val falas = Legendas.deTx3g(amostras, duracao)
            if (falas.isEmpty()) throw ErroDeLegenda("Nenhuma legenda SRT, WebVTT, ASS ou TTML válida nesta codificação.")
            return TrilhaDeLegenda(nome, FerramentasDeTexto.SRT, falas)
        } finally {
            extrator.release()
        }
    }

    /** Lista as trilhas pelo cabeçalho que o FFmpeg descreve ao abrir a entrada por pipe. */
    private suspend fun listarMatroska(context: Context, uri: Uri): List<LegendaEmbutida> {
        if (!Ffmpeg.disponivel(context)) return emptyList()
        val texto = comPipe(context, uri, listOf("-hide_banner", "-nostdin", "-f", "matroska", "-i", "pipe:0"), 32L * 1024 * 1024, lerErro = true)
            ?: return emptyList()
        val padrao = Regex("""Stream #0:\d+(?:\((\w+)\))?: Subtitle: (\w+)""")
        return padrao.findAll(texto).mapIndexed { ordem, achado ->
            val codec = achado.groupValues[2]
            LegendaEmbutida(ordem, codec, achado.groupValues[1].ifEmpty { null }, codec in CODECS_DE_TEXTO)
        }.toList()
    }

    private suspend fun extrairMatroska(context: Context, uri: Uri, trilha: LegendaEmbutida, ferramentas: FerramentasDeTexto, nome: String): TrilhaDeLegenda {
        val ass = trilha.codec == "ass" || trilha.codec == "ssa"
        val saida = comPipe(context, uri, listOf("-hide_banner", "-nostdin", "-v", "error", "-f", "matroska", "-i", "pipe:0",
            "-map", "0:s:${trilha.ordem}", "-c:s", if (ass) "ass" else "srt", "-f", if (ass) "ass" else "srt", "pipe:1"), Long.MAX_VALUE, lerErro = false)
            ?: throw ErroDeLegenda("O FFmpeg não conseguiu extrair esta legenda.")
        return Legendas.ler(ferramentas, nome, saida.toByteArray())
    }

    /**
     * Roda o FFmpeg alimentando o arquivo pelo stdin. Devolve o stderr (`lerErro`) ou o stdout,
     * limitado a 4 MiB; `limiteDeEntrada` encerra a cópia quando o cabeçalho já bastou.
     */
    private suspend fun comPipe(context: Context, uri: Uri, argumentos: List<String>, limiteDeEntrada: Long, lerErro: Boolean): String? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val programa = java.io.File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
            val processo = ProcessBuilder(listOf(programa.absolutePath) + argumentos).directory(context.cacheDir).start()
            val alimentador = Thread {
                try {
                    context.contentResolver.openInputStream(uri)?.use { entrada ->
                        processo.outputStream.use { pipe ->
                            val bloco = ByteArray(1 shl 16)
                            var copiado = 0L
                            while (copiado < limiteDeEntrada) {
                                val lidos = entrada.read(bloco)
                                if (lidos < 0) break
                                pipe.write(bloco, 0, lidos)
                                copiado += lidos
                            }
                        }
                    }
                } catch (_: IOException) {
                    // O FFmpeg fecha o pipe quando já leu o que precisava.
                }
            }.apply { isDaemon = true; start() }
            val outro = Thread {
                try {
                    (if (lerErro) processo.inputStream else processo.errorStream).use { fluxo ->
                        val descarte = ByteArray(1 shl 14)
                        while (fluxo.read(descarte) >= 0) Unit
                    }
                }
                catch (_: IOException) { }
            }.apply { isDaemon = true; start() }
            try {
                val fluxo = if (lerErro) processo.errorStream else processo.inputStream
                val bytes = kotlinx.coroutines.runInterruptible { fluxo.use { it.readNBytesLimitado(Legendas.LIMITE_BYTES + 1) } }
                processo.waitFor()
                alimentador.join(2_000)
                outro.join(2_000)
                when {
                    bytes.size > Legendas.LIMITE_BYTES -> throw ErroDeLegenda("Legendas externas têm limite de 4 MiB por trilha.")
                    !lerErro && (processo.exitValue() != 0 || bytes.isEmpty()) -> null
                    else -> String(bytes, Charsets.UTF_8)
                }
            } finally {
                if (processo.isAlive) processo.destroyForcibly()
            }
        }

    private fun java.io.InputStream.readNBytesLimitado(limite: Int): ByteArray {
        val saida = java.io.ByteArrayOutputStream()
        val bloco = ByteArray(1 shl 14)
        while (saida.size() < limite) {
            val lidos = read(bloco, 0, minOf(bloco.size, limite - saida.size()))
            if (lidos < 0) break
            saida.write(bloco, 0, lidos)
        }
        return saida.toByteArray()
    }
}
