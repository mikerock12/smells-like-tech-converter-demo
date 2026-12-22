package br.com.smellsliketech.converter.player

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

internal class DocumentoDeTextoDoPlayer private constructor(
    private val original: ByteArray,
    private val codificar: (String) -> ByteArray?,
    private val bom: ByteArray,
    private val quebra: String,
    val misturado: Boolean,
    val texto: String,
    /** Falso quando a codificação escolhida não devolveria os mesmos bytes: o texto abre só para leitura. */
    val exato: Boolean = true,
) {
    fun copia(editado: String): ByteArray {
        val normalizado = normalizar(editado)
        if (normalizado == texto) return original.copyOf()
        require(exato && !misturado && normalizado.length <= LIMITE)
        validar(normalizado)
        val restaurado = normalizado.replace("\n", quebra)
        val bytes = if (restaurado.isEmpty()) ByteArray(0) else codificar(restaurado) ?: throw SemRepresentacao()
        require(bytes.size <= LIMITE - bom.size)
        return bom + bytes
    }

    /** A codificação escolhida não tem byte para algum caractere do texto editado. */
    class SemRepresentacao : IllegalArgumentException("Esta codificação não representa todos os caracteres do texto.")

    companion object {
        const val LIMITE = 2 * 1024 * 1024

        fun abrir(bytes: ByteArray, formato: Int): DocumentoDeTextoDoPlayer {
            require(bytes.size <= LIMITE)
            val (nome, assinatura) = when (formato) {
                0x401 -> "UTF-8" to intArrayOf()
                0x402 -> "UTF-8" to intArrayOf(0xef, 0xbb, 0xbf)
                0x403 -> "UTF-16LE" to intArrayOf(0xff, 0xfe)
                0x404 -> "UTF-16BE" to intArrayOf(0xfe, 0xff)
                0x405 -> "UTF-32LE" to intArrayOf(0xff, 0xfe, 0, 0)
                0x406 -> "UTF-32BE" to intArrayOf(0, 0, 0xfe, 0xff)
                else -> throw IllegalArgumentException("Formato de texto desconhecido")
            }
            val bom = assinatura.map(Int::toByte).toByteArray()
            require(bytes.size >= bom.size && bom.indices.all { bytes[it] == bom[it] })
            val encoding = charset(nome)
            val fonte = encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, bom.size, bytes.size - bom.size)).toString()
            val codificar = { texto: String ->
                val saida = encoding.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(texto))
                ByteArray(saida.remaining()).also { saida.get(it) }
            }
            return criar(bytes, codificar, bom, fonte)
        }

        /**
         * Abre texto numa codificação legada escolhida pelo usuário. Os dois sentidos passam
         * pelo núcleo Rust e devolvem null em vez de substituir caracteres. Se codificar o texto
         * lido não devolver os mesmos bytes, o documento abre só para leitura.
         */
        fun abrirLegado(
            bytes: ByteArray,
            codificacao: Int,
            decodificar: (Int, ByteArray) -> String? = { id, entrada -> FerramentasDeTexto().decodificar(entrada, id)?.texto },
            codificar: (Int, String) -> ByteArray? = { id, texto -> FerramentasDeTexto().codificar(texto, id) },
        ): DocumentoDeTextoDoPlayer {
            require(bytes.size <= LIMITE)
            val fonte = if (bytes.isEmpty()) "" else requireNotNull(decodificar(codificacao, bytes)) {
                "Os bytes do arquivo não são válidos nesta codificação."
            }
            val exato = bytes.isEmpty() || codificar(codificacao, fonte)?.contentEquals(bytes) == true
            return criar(bytes, { codificar(codificacao, it) }, ByteArray(0), fonte, exato)
        }

        private fun criar(bytes: ByteArray, codificar: (String) -> ByteArray?, bom: ByteArray, fonte: String, exato: Boolean = true): DocumentoDeTextoDoPlayer {
            validar(fonte)
            val finais = Regex("\r\n|\r|\n").findAll(fonte).map { it.value }.distinct().take(2).toList()
            return DocumentoDeTextoDoPlayer(bytes.copyOf(), codificar, bom, finais.firstOrNull() ?: "\n",
                finais.size > 1, normalizar(fonte), exato)
        }

        /** IDs estáveis do núcleo Rust (`encoding.rs` e `text_formats.rs`). */
        val CODIFICACOES = listOf(
            1 to "Windows-1252", 2 to "ISO-8859-1", 3 to "ISO-8859-15",
            20 to "Windows-1250", 19 to "Windows-1251", 21 to "Windows-1253", 22 to "Windows-1254",
            23 to "Windows-1255", 24 to "Windows-1256", 25 to "Windows-1257", 26 to "Windows-1258",
            27 to "Windows-874", 28 to "ISO-8859-2", 29 to "ISO-8859-5", 30 to "ISO-8859-7",
            17 to "KOI8-R", 18 to "KOI8-U", 31 to "IBM866", 32 to "Mac Roman",
            10 to "Shift_JIS", 11 to "EUC-JP", 12 to "ISO-2022-JP", 13 to "GBK", 14 to "GB18030",
            15 to "Big5", 16 to "EUC-KR",
        )

        private fun normalizar(texto: String) = texto.replace("\r\n", "\n").replace('\r', '\n')

        private fun validar(texto: String) {
            require(texto.none { it < ' ' && it !in "\t\r\n\u000c" })
        }
    }
}
