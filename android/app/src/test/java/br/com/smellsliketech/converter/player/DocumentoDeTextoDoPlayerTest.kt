package br.com.smellsliketech.converter.player

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.CharacterCodingException

class DocumentoDeTextoDoPlayerTest {
    @Test fun preservaCodificacaoBomUnicodeEQuebraDeLinha() {
        val encodings = listOf(
            Triple(0x401, "UTF-8", byteArrayOf()),
            Triple(0x402, "UTF-8", byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte())),
            Triple(0x403, "UTF-16LE", byteArrayOf(-1, -2)),
            Triple(0x404, "UTF-16BE", byteArrayOf(-2, -1)),
            Triple(0x405, "UTF-32LE", byteArrayOf(-1, -2, 0, 0)),
            Triple(0x406, "UTF-32BE", byteArrayOf(0, 0, -2, -1)),
        )
        for ((formato, nome, bom) in encodings) {
            for (separador in listOf("\n", "\r", "\r\n")) {
                fun bytes(texto: String) = bom + texto.replace("\n", separador).toByteArray(charset(nome))
                val documento = DocumentoDeTextoDoPlayer.abrir(bytes("ação\n🎧\n"), formato)
                assertEquals("ação\n🎧\n", documento.texto)
                assertArrayEquals(bytes("revisão\n🎧\n"), documento.copia("revisão\r\n🎧\r\n"))
            }
        }
    }

    @Test fun arquivosIrregularesSoPermitemCopiaDosBytesOriginais() {
        val bytes = "a\rb\r\nc\n".toByteArray()
        val documento = DocumentoDeTextoDoPlayer.abrir(bytes, 0x401)
        assertTrue(documento.misturado)
        assertArrayEquals(bytes, documento.copia("a\nb\nc\n"))
        assertThrows(IllegalArgumentException::class.java) { documento.copia("d") }
    }

    @Test fun recusaSequenciasInvalidasDadosBinariosEEdicaoGrande() {
        assertThrows(CharacterCodingException::class.java) { DocumentoDeTextoDoPlayer.abrir(byteArrayOf(-64, -128), 0x401) }
        assertThrows(IllegalArgumentException::class.java) { DocumentoDeTextoDoPlayer.abrir(byteArrayOf(65, 0, 66), 0x401) }
        val aberto = DocumentoDeTextoDoPlayer.abrir("texto".toByteArray(), 0x401)
        assertThrows(CharacterCodingException::class.java) { aberto.copia("\ud800") }
        assertThrows(IllegalArgumentException::class.java) { aberto.copia("ç".repeat(DocumentoDeTextoDoPlayer.LIMITE)) }
    }

    @Test
    fun textoLegadoFazIdaEVoltaSemSubstituirCaracteres() {
        // Latin-1 estrito no lugar do núcleo Rust: null para o que a codificação não define.
        val decodificar = { _: Int, b: ByteArray -> if (b.any { (it.toInt() and 0xff) in 0x80..0x9f }) null else String(CharArray(b.size) { (b[it].toInt() and 0xff).toChar() }) }
        val codificar = { _: Int, t: String -> if (t.any { it.code > 0xff }) null else ByteArray(t.length) { t[it].code.toByte() } }
        val origem = byteArrayOf(0x50, 0x72, 0x65, 0xe7.toByte(), 0x6f, 0x0d, 0x0a)
        val documento = DocumentoDeTextoDoPlayer.abrirLegado(origem, 2, decodificar, codificar)
        assertEquals("Preço\n", documento.texto)
        assertArrayEquals(origem, documento.copia("Preço\n"))
        assertArrayEquals(byteArrayOf(0xe1.toByte(), 0x0d, 0x0a), documento.copia("á\n"))
        assertThrows(DocumentoDeTextoDoPlayer.SemRepresentacao::class.java) { documento.copia("€\n") }
        assertThrows(IllegalArgumentException::class.java) { DocumentoDeTextoDoPlayer.abrirLegado(byteArrayOf(0x41, 0x85.toByte()), 2, decodificar, codificar) }
        assertThrows(IllegalArgumentException::class.java) { DocumentoDeTextoDoPlayer.abrirLegado(byteArrayOf(0x41, 0), 2, decodificar, codificar) }
    }
}
