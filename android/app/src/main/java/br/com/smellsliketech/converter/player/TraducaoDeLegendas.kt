package br.com.smellsliketech.converter.player

import br.com.smellsliketech.converter.musica.InferenciaOnnx
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.text.Normalizer
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Tradução local de legendas para português (P08.5), igual ao site e ao Windows: o núcleo Rust
 * (operações 17 e 18) divide as falas em frases, tokeniza e remonta; os modelos OPUS-MT (CC BY 4.0)
 * rodam no ONNX Runtime do app. Os tempos não mudam e o texto não sai do aparelho. Sem inglês na
 * origem, a legenda passa pelo inglês (pivô). Os modelos são baixados uma vez e conferidos pelo SHA-256.
 */
internal class TraducaoDeLegendas(
    private val pasta: File,
    catalogo: String,
    private val nativo: (Int, ByteArray, ByteArray) -> ByteArray? = PlayerNative::textTool,
) {
    data class Arquivo(val nome: String, val bytes: Long, val sha256: String)
    data class Modelo(val chave: String, val inicio: Int, val fim: Int, val vazio: Int,
                      val encoder: Arquivo, val decoder: Arquivo, val tokenizer: Arquivo) {
        val arquivos get() = listOf(encoder, decoder, tokenizer)
    }
    data class Andamento(val feitas: Int, val total: Int, val etapa: Int, val etapas: Int)

    /** Gera os ids de saída de uma frase; o padrão usa os modelos ONNX da pasta. */
    fun interface Gerador : AutoCloseable {
        fun gerar(ids: IntArray): IntArray
        override fun close() {}
    }

    val endereco: String
    val modelos: Map<String, Modelo>

    init {
        val raiz = JSONObject(catalogo)
        endereco = raiz.getString("endereco")
        val lista = raiz.getJSONObject("modelos")
        modelos = lista.keys().asSequence().associateWith { chave ->
            val item = lista.getJSONObject(chave)
            val arquivos = item.getJSONObject("arquivos")
            fun ler(nome: String) = arquivos.getJSONObject(nome).let { Arquivo(it.getString("nome"), it.getLong("bytes"), it.getString("sha256")) }
            Modelo(chave, item.getInt("inicio"), item.getInt("fim"), item.getInt("vazio"), ler("encoder"), ler("decoder"), ler("tokenizer"))
        }
    }

    fun etapas(ingles: Boolean): List<Modelo> = if (ingles) listOf(modelos.getValue("en-pt")) else listOf(modelos.getValue("mul-en"), modelos.getValue("en-pt"))
    fun bytesDoDownload(ingles: Boolean): Long = etapas(ingles).flatMap { it.arquivos }.sumOf { it.bytes }
    fun arquivo(item: Arquivo) = File(pasta, item.nome)
    fun instalado(ingles: Boolean) = etapas(ingles).flatMap { it.arquivos }.all { arquivo(it).let { f -> f.isFile && f.length() == it.bytes } }

    fun remover() = modelos.values.flatMap { it.arquivos }.forEach { arquivo(it).delete() }

    /** Baixa o que faltar, conferindo tamanho e SHA-256 antes de guardar cada arquivo. */
    suspend fun baixar(ingles: Boolean, progresso: (Double) -> Unit) = withContext(Dispatchers.IO) {
        val arquivos = etapas(ingles).flatMap { it.arquivos }
        val total = arquivos.sumOf { it.bytes }.toDouble()
        var feito = 0L
        pasta.mkdirs()
        for (item in arquivos) {
            val destino = arquivo(item)
            if (destino.isFile && destino.length() == item.bytes) { feito += item.bytes; continue }
            val temp = File.createTempFile("traducao-", ".baixando", pasta)
            val conexao = URL(endereco + item.nome).openConnection() as HttpURLConnection
            conexao.connectTimeout = 20_000
            conexao.readTimeout = 60_000
            try {
                check(conexao.responseCode == 200) { "Não foi possível baixar o tradutor. Confira a conexão e tente de novo." }
                val resumo = MessageDigest.getInstance("SHA-256")
                var recebido = 0L
                conexao.inputStream.use { entrada ->
                    temp.outputStream().use { saida ->
                        val b = ByteArray(1 shl 16)
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = entrada.read(b)
                            if (n < 0) break
                            recebido += n
                            check(recebido <= item.bytes) { "O tradutor baixado é maior que o esperado." }
                            saida.write(b, 0, n)
                            resumo.update(b, 0, n)
                            progresso((feito + recebido) / total)
                        }
                    }
                }
                val hex = resumo.digest().joinToString("") { "%02x".format(it) }
                check(hex == item.sha256 && recebido == item.bytes) { "O tradutor baixado não confere e foi descartado." }
                check(temp.renameTo(destino)) { "Não foi possível guardar o tradutor." }
            } finally {
                conexao.disconnect()
                temp.delete()
            }
            feito += item.bytes
        }
        progresso(1.0)
    }

    /** Traduz o texto das falas e devolve falas novas, com os mesmos tempos. */
    suspend fun traduzir(falas: List<Fala>, ingles: Boolean, abrir: (Modelo) -> Gerador = ::abrirOnnx,
                         andamento: (Andamento) -> Unit = {}): List<Fala> = withContext(Dispatchers.Default) {
        val trabalho = coroutineContext[Job]
        val etapas = etapas(ingles)
        var textos = falas.map { it.texto }
        etapas.forEachIndexed { etapa, modelo ->
            val tokenizador = arquivo(modelo.tokenizer).readBytes()
            textos = executar(tokenizador, textos, { frases, aviso ->
                abrir(modelo).use { gerador ->
                    frases.mapIndexed { indice, ids ->
                        trabalho?.ensureActive()
                        (if (ids.isEmpty()) ids else gerador.gerar(ids)).also { aviso(indice + 1) }
                    }
                }
            }) { feitas, total -> andamento(Andamento(feitas, total, etapa, etapas.size)) }
        }
        falas.mapIndexed { indice, fala -> fala.copy(texto = textos[indice]) }
    }

    /** Prepara as falas, gera cada frase e remonta; separado para testar sem o modelo. */
    fun executar(tokenizador: ByteArray, textos: List<String>,
                 gerar: (List<IntArray>, (Int) -> Unit) -> List<IntArray>,
                 andamento: (Int, Int) -> Unit = { _, _ -> }): List<String> {
        val pacote = empacotar(textos)
        val frases = frases(nativo(OP_PREPARAR, tokenizador, pacote))
        val geradas = gerar(frases) { feitas -> andamento(feitas, frases.size) }
        val saida = nativo(OP_MONTAR, tokenizador, empacotarGeradas(pacote, geradas))
        check(saida != null && saida.isNotEmpty() && saida[0].toInt() == 0) { "A tradução não pôde ser remontada." }
        val leitor = ByteBuffer.wrap(saida, 1, saida.size - 1).order(ByteOrder.LITTLE_ENDIAN)
        val resultado = List(leitor.int) {
            val bytes = ByteArray(leitor.int)
            leitor.get(bytes)
            String(bytes, Charsets.UTF_8)
        }
        check(resultado.size == textos.size) { "A tradução não pôde ser remontada." }
        return resultado
    }

    private fun abrirOnnx(modelo: Modelo): Gerador {
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val codificador = InferenciaOnnx(arquivo(modelo.encoder).path, threads)
        val decodificador = try { InferenciaOnnx(arquivo(modelo.decoder).path, threads) } catch (e: Throwable) { codificador.close(); throw e }
        return object : Gerador {
            override fun gerar(ids: IntArray): IntArray {
                val entrada = LongArray(ids.size) { ids[it].toLong() }
                val oculto = codificador.codificarTraducao(entrada)
                val saida = ArrayList<Int>().apply { add(modelo.inicio) }
                repeat(limite(ids.size)) {
                    val logits = decodificador.decodificarTraducao(LongArray(saida.size) { saida[it].toLong() }, oculto, ids.size)
                    val proximo = escolher(logits, modelo.vazio)
                    if (proximo == modelo.fim || proximo < 0) return saida.drop(1).toIntArray()
                    saida.add(proximo)
                }
                return saida.drop(1).toIntArray()
            }

            override fun close() {
                codificador.close()
                decodificador.close()
            }
        }
    }

    companion object {
        const val OP_PREPARAR = 17
        const val OP_MONTAR = 18
        const val CATALOGO = "modelos.json"

        /** Busca gulosa: o maior logit a cada passo, nunca o token de preenchimento. */
        fun escolher(logits: FloatArray, vazio: Int): Int {
            var melhor = -1
            var valor = Float.NEGATIVE_INFINITY
            for (i in logits.indices) if (i != vazio && logits[i] > valor) { valor = logits[i]; melhor = i }
            return melhor
        }

        fun limite(tamanho: Int) = minOf(256, tamanho * 3 + 10)

        fun empacotar(textos: List<String>): ByteArray {
            val saida = ByteArrayOutputStream()
            fun u32(valor: Int) = saida.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(valor).array())
            u32(textos.size)
            for (texto in textos) {
                val bytes = Normalizer.normalize(texto, Normalizer.Form.NFKC).toByteArray(Charsets.UTF_8)
                u32(bytes.size)
                saida.write(bytes)
            }
            return saida.toByteArray()
        }

        fun frases(saida: ByteArray?): List<IntArray> {
            check(saida != null && saida.isNotEmpty() && saida[0].toInt() == 0) { "A legenda não pôde ser preparada para a tradução." }
            val leitor = ByteBuffer.wrap(saida, 1, saida.size - 1).order(ByteOrder.LITTLE_ENDIAN)
            return List(leitor.int) { IntArray(leitor.int) { leitor.int } }
        }

        fun empacotarGeradas(pacote: ByteArray, geradas: List<IntArray>): ByteArray {
            val tamanho = 4 + geradas.sumOf { 4 + it.size * 4 }
            val corpo = ByteBuffer.allocate(tamanho).order(ByteOrder.LITTLE_ENDIAN)
            corpo.putInt(geradas.size)
            for (ids in geradas) {
                corpo.putInt(ids.size)
                ids.forEach(corpo::putInt)
            }
            return pacote + corpo.array()
        }
    }
}
