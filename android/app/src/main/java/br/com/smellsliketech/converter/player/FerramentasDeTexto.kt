package br.com.smellsliketech.converter.player

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Ferramentas do editor no núcleo Rust (`text_tools.rs`): busca e substituição em tempo
 * linear, contagem, ir à linha, JSON e o diff mostrado antes de salvar. As posições são
 * unidades UTF-16, as mesmas do `String` e do campo de texto do Compose.
 */
internal class FerramentasDeTexto(private val nativo: (Int, ByteArray, ByteArray) -> ByteArray? = PlayerNative::textTool) {
    data class Busca(val estado: Int, val trechos: List<IntRange>)
    data class Substituicao(val estado: Int, val total: Int, val texto: String?)
    data class Contagem(val linhas: Int, val palavras: Int, val caracteres: Int, val bytes: Int)
    data class Json(val estado: Int, val texto: String?, val linha: Int, val coluna: Int)

    fun buscar(texto: String, consulta: String, opcoes: Int): Busca {
        val saida = executar(BUSCAR, texto, byteArrayOf(opcoes.toByte()) + consulta.toByteArray())
        if (saida.estado == PADRAO_INVALIDO) return Busca(saida.estado, emptyList())
        return Busca(saida.estado, List(saida.palavra(0)) { saida.palavra(1 + it * 2) until saida.palavra(2 + it * 2) })
    }

    fun substituir(texto: String, consulta: String, novo: String, opcoes: Int, somente: Int? = null): Substituicao {
        val padrao = consulta.toByteArray()
        val argumento = ByteBuffer.allocate(9 + padrao.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(opcoes.toByte()).putInt(somente ?: -1).putInt(padrao.size).put(padrao).array()
        val saida = executar(SUBSTITUIR, texto, argumento + novo.toByteArray())
        return if (saida.estado == OK) Substituicao(OK, saida.palavra(0), saida.texto(5)) else Substituicao(saida.estado, 0, null)
    }

    fun contar(texto: String): Contagem {
        val saida = executar(CONTAR, texto, ByteArray(0))
        return Contagem(saida.palavra(0), saida.palavra(1), saida.palavra(2), saida.palavra(3))
    }

    /** Devolve o deslocamento UTF-16 do início da linha (a partir de 1) e a linha usada. */
    fun linha(texto: String, linha: Int): Pair<Int, Int> {
        val saida = executar(LINHA, texto, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(linha.coerceAtLeast(0)).array())
        return saida.palavra(0) to saida.palavra(1)
    }

    fun json(texto: String, recuo: Int): Json {
        val saida = executar(JSON, texto, byteArrayOf(recuo.toByte()))
        return when (saida.estado) {
            JSON_INVALIDO -> Json(JSON_INVALIDO, null, saida.palavra(0), saida.palavra(1))
            OK -> Json(OK, saida.texto(1), 0, 0)
            else -> Json(saida.estado, null, 0, 0)
        }
    }

    fun diferencas(antes: String, depois: String): Pair<Int, String> {
        val saida = executar(DIFF, depois, antes.toByteArray())
        return saida.estado to saida.texto(1)
    }

    data class Trecho(val inicio: Int, val fim: Int, val tipo: Int)
    data class TrechoMarkdown(val estilo: Int, val texto: String)
    data class BlocoMarkdown(val tipo: Int, val nivel: Int, val trechos: List<TrechoMarkdown>)
    data class JanelaCsv(val total: Int, val colunas: Int, val separador: Int, val linhas: List<List<String>>)
    data class Decodificado(val texto: String, val exato: Boolean)

    /** Trechos realçados que tocam [inicio, fim). O analisador lê desde o começo, para o estado ficar certo. */
    fun realcar(texto: String, linguagem: Int, inicio: Int = 0, fim: Int = Int.MAX_VALUE): Pair<Int, List<Trecho>> {
        val argumento = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
            .put(linguagem.toByte()).putInt(inicio.coerceAtLeast(0)).putInt(if (fim == Int.MAX_VALUE) -1 else fim).array()
        val leitor = Leitor(executar(REALCAR, texto, argumento).bytes)
        if (leitor.estado != OK && leitor.estado != LIMITE) return leitor.estado to emptyList()
        return leitor.estado to List(leitor.u32()) { Trecho(leitor.u32(), leitor.u32(), leitor.u8()) }
    }

    /** Markdown em blocos e trechos com estilo. HTML continua texto literal e nada é buscado na rede. */
    fun markdown(texto: String): Pair<Int, List<BlocoMarkdown>> {
        val leitor = Leitor(executar(MARKDOWN, texto, ByteArray(0)).bytes)
        if (leitor.estado != OK && leitor.estado != LIMITE) return leitor.estado to emptyList()
        return leitor.estado to List(leitor.u32()) {
            val (tipo, nivel) = leitor.u8() to leitor.u8()
            BlocoMarkdown(tipo, nivel, List(leitor.u32()) { TrechoMarkdown(leitor.u8(), leitor.texto()) })
        }
    }

    /** Linhas [primeira, primeira + quantas) de um CSV/TSV. Separador 0 detecta vírgula, ponto e vírgula, tab ou barra. */
    fun csv(texto: String, separador: Int, primeira: Int, quantas: Int): Pair<Int, JanelaCsv?> {
        val argumento = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
            .put(separador.toByte()).putInt(primeira.coerceAtLeast(0)).putInt(quantas.coerceIn(0, 10_000)).array()
        val leitor = Leitor(executar(CSV, texto, argumento).bytes)
        if (leitor.estado != OK && leitor.estado != LIMITE) return leitor.estado to null
        val (total, colunas, usado) = Triple(leitor.u32(), leitor.u32(), leitor.u8())
        val linhas = List(leitor.u32()) { List(leitor.u32()) { leitor.texto() } }
        return leitor.estado to JanelaCsv(total, colunas, usado, linhas)
    }

    /** Troca uma célula, com aspas quando precisa. Só os bytes da célula mudam; linha == total acrescenta uma linha. */
    fun definirCelula(texto: String, separador: Int, linha: Int, coluna: Int, valor: String): Pair<Int, String?> {
        val argumento = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN).put(separador.toByte()).putInt(linha).putInt(coluna).array()
        val saida = executar(CSV_DEFINIR, texto, argumento + valor.toByteArray())
        return if (saida.estado == OK) OK to saida.texto(1) else saida.estado to null
    }

    /** Decodifica bytes numa codificação legada. `exato` é falso quando salvar não devolveria os mesmos bytes. */
    fun decodificar(bytes: ByteArray, codificacao: Int): Decodificado? {
        val saida = Saida(nativo(DECODIFICAR, bytes, byteArrayOf(codificacao.toByte())) ?: return null)
        return if (saida.estado == OK) Decodificado(saida.texto(2), saida.bytes[1].toInt() == 1) else null
    }

    /** Codifica texto numa codificação legada, ou null quando algum caractere não tem representação. */
    fun codificar(texto: String, codificacao: Int): ByteArray? {
        val saida = Saida(nativo(CODIFICAR, texto.toByteArray(), byteArrayOf(codificacao.toByte())) ?: return null)
        return if (saida.estado == OK) saida.bytes.copyOfRange(1, saida.bytes.size) else null
    }

    /**
     * Lê SRT, WebVTT, ASS/SSA ou TTML. `codificacao` 0 aceita UTF-8 e UTF-16 com BOM. Devolve o
     * estado do núcleo e a trilha (nula fora de OK).
     */
    fun legendas(bytes: ByteArray, codificacao: Int = 0): Pair<Int, Pair<Int, List<Fala>>?> {
        val saida = nativo(LEGENDAS, bytes, byteArrayOf(codificacao.toByte())) ?: return INVALIDO to null
        val leitor = Leitor(saida)
        if (leitor.estado != OK) return leitor.estado to null
        val formato = leitor.u8()
        val falas = List(leitor.u32()) { Fala(leitor.u64(), leitor.u64(), leitor.texto()) }
        return OK to (formato to falas)
    }

    /** Escreve as falas em SRT, WebVTT ou ASS; null quando o formato não representa o texto. */
    fun escreverLegendas(falas: List<Fala>, formato: Int): String? {
        val corpo = java.io.ByteArrayOutputStream()
        val numero = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        fun u32(valor: Int) { numero.clear(); numero.putInt(valor); corpo.write(numero.array(), 0, 4) }
        fun u64(valor: Long) { numero.clear(); numero.putLong(valor); corpo.write(numero.array(), 0, 8) }
        u32(falas.size)
        for (fala in falas) {
            u64(fala.inicio); u64(fala.fim)
            val texto = fala.texto.toByteArray()
            u32(texto.size); corpo.write(texto)
        }
        val saida = nativo(ESCREVER_LEGENDAS, corpo.toByteArray(), byteArrayOf(formato.toByte())) ?: return null
        return if (saida[0].toInt() == OK) String(saida, 1, saida.size - 1, Charsets.UTF_8) else null
    }

    private class Leitor(private val bytes: ByteArray) {
        private var posicao = 1
        val estado get() = bytes[0].toInt()
        fun u8() = bytes[posicao++].toInt() and 0xff
        fun u32(): Int = ByteBuffer.wrap(bytes, posicao, 4).order(ByteOrder.LITTLE_ENDIAN).int.also { posicao += 4 }
        fun u64(): Long = ByteBuffer.wrap(bytes, posicao, 8).order(ByteOrder.LITTLE_ENDIAN).long.also { posicao += 8 }
        fun texto(): String {
            val tamanho = u32()
            return String(bytes, posicao, tamanho, Charsets.UTF_8).also { posicao += tamanho }
        }
    }

    /** Deslocamento UTF-16 de uma posição 1-based de linha e coluna em caracteres. */
    fun posicao(texto: String, linha: Int, coluna: Int): Int {
        var indice = linha(texto, linha).first
        repeat((coluna - 1).coerceAtLeast(0)) {
            if (indice < texto.length) indice += if (Character.isHighSurrogate(texto[indice])) 2 else 1
        }
        return indice.coerceAtMost(texto.length)
    }

    private class Saida(val bytes: ByteArray) {
        val estado get() = bytes[0].toInt()
        fun palavra(indice: Int) = ByteBuffer.wrap(bytes, 1 + indice * 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        fun texto(inicio: Int) = String(bytes, inicio, bytes.size - inicio, Charsets.UTF_8)
    }

    private fun executar(op: Int, texto: String, argumento: ByteArray) =
        Saida(nativo(op, texto.toByteArray(), argumento) ?: throw IllegalArgumentException("A ferramenta recusou este texto."))

    companion object {
        /** Linguagem do realce pela extensão do arquivo. */
        fun linguagemDe(nome: String): Int = when (nome.substringAfterLast('.', "").lowercase()) {
            "json", "geojson", "webmanifest", "jsonc" -> L_JSON
            "md", "markdown", "mdown" -> L_MARKDOWN
            "csv", "tsv" -> L_CSV
            "c", "h", "cpp", "hpp", "cc", "cs", "java", "kt", "kts", "js", "mjs", "cjs", "ts", "tsx", "jsx", "rs", "go", "swift",
            "dart", "css", "scss", "less", "php", "scala", "gradle" -> L_CODIGO
            "py", "sh", "bash", "zsh", "ps1", "psm1", "rb", "pl", "r", "dockerfile", "makefile", "cmake" -> L_CERQUILHA
            "html", "htm", "xml", "xhtml", "svg", "xaml", "csproj", "props", "targets", "plist", "vue" -> L_MARCACAO
            "ini", "cfg", "conf", "toml", "yaml", "yml", "properties", "env", "editorconfig", "gitignore" -> L_CONFIG
            "srt", "vtt" -> L_LEGENDA
            else -> SIMPLES
        }
        const val REGEX = 1
        const val IGNORAR_CAIXA = 2
        const val PALAVRA_INTEIRA = 4
        const val OK = 0
        const val PADRAO_INVALIDO = 1
        const val LIMITE = 2
        const val JSON_INVALIDO = 3
        const val SEM_REPRESENTACAO = 4
        const val FORA_DO_INTERVALO = 5
        const val SIMPLES = 0
        const val L_JSON = 1
        const val L_MARKDOWN = 2
        const val L_CSV = 3
        const val L_CODIGO = 4
        const val L_CERQUILHA = 5
        const val L_MARCACAO = 6
        const val L_CONFIG = 7
        const val L_LEGENDA = 8
        const val T_COMENTARIO = 4
        const val B_PARAGRAFO = 1
        const val B_TITULO = 2
        const val B_ITEM = 3
        const val B_CITACAO = 4
        const val B_CODIGO = 5
        const val B_REGUA = 6
        const val B_LINHA = 7
        const val E_NEGRITO = 1
        const val E_ITALICO = 2
        const val E_CODIGO = 4
        const val E_LINK = 8
        const val E_RISCADO = 16
        const val E_URL = 32
        const val E_CELULA = 64
        private const val REALCAR = 7
        private const val MARKDOWN = 8
        private const val CSV = 9
        private const val CSV_DEFINIR = 10
        private const val DECODIFICAR = 13
        private const val CODIFICAR = 14
        private const val LEGENDAS = 15
        private const val ESCREVER_LEGENDAS = 16
        const val INVALIDO = 6
        const val SRT = 1
        const val VTT = 2
        const val ASS = 3
        const val TTML = 4
        private const val BUSCAR = 1
        private const val SUBSTITUIR = 2
        private const val CONTAR = 3
        private const val JSON = 4
        private const val DIFF = 5
        private const val LINHA = 6
    }
}

/** Desfazer e refazer do editor. Digitação contínua vira um passo; substituições e formatação, passos próprios. */
internal class HistoricoDeTexto(atual: String, private val orcamento: Int = ORCAMENTO, private val passos: Int = PASSOS) {
    private val passado = ArrayDeque<String>()
    private val futuro = ArrayDeque<String>()
    private var ultimo = Long.MIN_VALUE
    var atual = atual
        private set
    val podeDesfazer get() = passado.isNotEmpty()
    val podeRefazer get() = futuro.isNotEmpty()

    fun registrar(proximo: String, agora: Long, agrupar: Boolean = true) {
        if (proximo == atual) return
        if (!agrupar || agora - ultimo > AGRUPAR_MS || passado.isEmpty()) passado.addLast(atual)
        ultimo = if (agrupar) agora else Long.MIN_VALUE
        atual = proximo
        futuro.clear()
        var tamanho = proximo.length.toLong() + passado.sumOf { it.length.toLong() }
        while (passado.size > passos || (passado.size > 1 && tamanho > orcamento)) tamanho -= passado.removeFirst().length
    }

    fun desfazer(): String? {
        val anterior = passado.removeLastOrNull() ?: return null
        futuro.addLast(atual)
        atual = anterior
        ultimo = Long.MIN_VALUE
        return atual
    }

    fun refazer(): String? {
        val proximo = futuro.removeLastOrNull() ?: return null
        passado.addLast(atual)
        atual = proximo
        ultimo = Long.MIN_VALUE
        return atual
    }

    companion object {
        const val PASSOS = 200
        const val ORCAMENTO = 32 * 1024 * 1024
        private const val AGRUPAR_MS = 1000L

        /** Linha e coluna (em caracteres, a partir de 1). CR, LF e CRLF encerram uma linha. */
        fun posicao(texto: String, deslocamento: Int): Pair<Int, Int> {
            val fim = deslocamento.coerceIn(0, texto.length)
            var linha = 1
            var inicio = 0
            for (i in 0 until fim) {
                if (texto[i] == '\r' && i + 1 < texto.length && texto[i + 1] == '\n') continue
                if (texto[i] == '\r' || texto[i] == '\n') { linha++; inicio = i + 1 }
            }
            var coluna = 1
            for (i in inicio until fim) if (!Character.isLowSurrogate(texto[i])) coluna++
            return linha to coluna
        }
    }
}
