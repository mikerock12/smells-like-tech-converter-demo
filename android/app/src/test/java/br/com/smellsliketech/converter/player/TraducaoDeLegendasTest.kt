package br.com.smellsliketech.converter.player

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tradução de legendas (P08.5) no computador: o catálogo é o mesmo do site e do Windows, e o
 * empacotamento segue o formato das operações 17 e 18 do núcleo Rust (aqui, um núcleo de mentira
 * que devolve uma frase por fala, já que a biblioteca nativa só roda no aparelho).
 */
class TraducaoDeLegendasTest {
    private fun raiz() = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "packages/converter-core/player-traducao/modelos.json").isFile }

    private fun catalogo() = File(raiz(), "packages/converter-core/player-traducao/modelos.json").readText()

    @Test
    fun catalogoEPivo() {
        val traducao = TraducaoDeLegendas(File("."), catalogo()) { _, _, _ -> null }
        assertEquals(listOf("en-pt"), traducao.etapas(true).map { it.chave })
        assertEquals(listOf("mul-en", "en-pt"), traducao.etapas(false).map { it.chave })
        assertTrue(traducao.endereco.startsWith("https://converter.smellsliketech.com.br/modelos/"))
        assertTrue(traducao.bytesDoDownload(false) > traducao.bytesDoDownload(true))
        traducao.modelos.values.flatMap { it.arquivos }.forEach {
            assertTrue(it.nome.startsWith("opus-mt-"))
            assertTrue(Regex("[0-9a-f]{64}").matches(it.sha256))
        }
    }

    @Test
    fun empacotaComNfkcEMontaNaOrdem() {
        val pacote = TraducaoDeLegendas.empacotar(listOf("ﬁm", "Olá"))
        val leitor = ByteBuffer.wrap(pacote).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(2, leitor.int)
        assertEquals(3, leitor.int) // "ﬁm" vira "fim" no NFKC
        // Núcleo de mentira: a operação 17 devolve uma frase [comprimento do texto] por fala;
        // a 18 devolve "frase N" para cada fala.
        val nucleo = { op: Int, _: ByteArray, arg: ByteArray ->
            val entrada = ByteBuffer.wrap(arg).order(ByteOrder.LITTLE_ENDIAN)
            val total = entrada.int
            val saida = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN).put(0)
            if (op == TraducaoDeLegendas.OP_PREPARAR) {
                saida.putInt(total)
                repeat(total) { val n = entrada.int; entrada.position(entrada.position() + n); saida.putInt(1).putInt(n) }
            } else {
                saida.putInt(total)
                repeat(total) { val texto = "frase ${it + 1}".toByteArray(); saida.putInt(texto.size).put(texto) }
            }
            saida.array().copyOf(saida.position())
        }
        val traducao = TraducaoDeLegendas(File("."), catalogo(), nucleo)
        val avisos = mutableListOf<Pair<Int, Int>>()
        val resultado = traducao.executar(ByteArray(0), listOf("ﬁm", "Olá"), { frases, aviso ->
            assertEquals(listOf(3, 4), frases.map { it.single() })
            frases.also { aviso(it.size) }
        }) { feitas, total -> avisos += feitas to total }
        assertEquals(listOf("frase 1", "frase 2"), resultado)
        assertEquals(listOf(2 to 2), avisos)
        assertEquals(2, TraducaoDeLegendas.escolher(floatArrayOf(1f, 9f, 3f), 1))
        assertEquals(256, TraducaoDeLegendas.limite(400))
    }
}
