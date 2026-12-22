package br.com.smellsliketech.converter.player

import java.io.InputStream

/**
 * Leitura paginada, só para leitura, de textos acima do orçamento do editor. Cada parte tem
 * cerca de [PARTE] bytes e termina numa fronteira de caractere: nenhum caractere fica partido
 * nem aparece duas vezes. Só a parte pedida é lida.
 */
internal object LeitorDeTextoGrande {
    const val PARTE = 256 * 1024

    data class Disposicao(val largura: Int, val bigEndian: Boolean, val bom: Int, val tamanho: Long) {
        val partes: Int get() = ((tamanho - bom + PARTE - 1) / PARTE).coerceAtLeast(1).toInt()
    }

    fun detectar(cabeca: ByteArray, tamanho: Long): Disposicao {
        fun tem(vararg assinatura: Int) = cabeca.size >= assinatura.size && assinatura.indices.all { (cabeca[it].toInt() and 0xff) == assinatura[it] }
        return when {
            tem(0xff, 0xfe, 0, 0) -> Disposicao(4, false, 4, tamanho)
            tem(0, 0, 0xfe, 0xff) -> Disposicao(4, true, 4, tamanho)
            tem(0xff, 0xfe) -> Disposicao(2, false, 2, tamanho)
            tem(0xfe, 0xff) -> Disposicao(2, true, 2, tamanho)
            tem(0xef, 0xbb, 0xbf) -> Disposicao(1, false, 3, tamanho)
            else -> Disposicao(1, false, 0, tamanho)
        }
    }

    /** `abrir` devolve um fluxo novo a partir do início do arquivo. */
    fun ler(abrir: () -> InputStream, disposicao: Disposicao, parte: Int): String {
        val indice = parte.coerceIn(0, disposicao.partes - 1)
        val inicio = disposicao.bom + indice.toLong() * PARTE
        val fim = minOf(disposicao.tamanho, inicio + PARTE)
        val extra = minOf(disposicao.tamanho - fim, 4L).toInt()
        val bytes = ByteArray((fim - inicio).toInt() + extra)
        abrir().use { fluxo ->
            var pular = inicio
            while (pular > 0) {
                val pulado = fluxo.skip(pular)
                if (pulado <= 0) { if (fluxo.read() < 0) throw java.io.EOFException(); pular-- } else pular -= pulado
            }
            var lidos = 0
            while (lidos < bytes.size) {
                val n = fluxo.read(bytes, lidos, bytes.size - lidos)
                if (n < 0) throw java.io.EOFException()
                lidos += n
            }
        }
        var de = 0
        var ate = (fim - inicio).toInt()
        return when (disposicao.largura) {
            1 -> {
                while (indice > 0 && de < ate && (bytes[de].toInt() and 0xc0) == 0x80) de++
                while (ate < bytes.size && (bytes[ate].toInt() and 0xc0) == 0x80) ate++
                String(bytes, de, ate - de, Charsets.UTF_8)
            }
            2 -> {
                ate -= ate % 2
                fun unidade(i: Int) = if (disposicao.bigEndian) ((bytes[i].toInt() and 0xff) shl 8) or (bytes[i + 1].toInt() and 0xff)
                else ((bytes[i + 1].toInt() and 0xff) shl 8) or (bytes[i].toInt() and 0xff)
                if (indice > 0 && ate - de >= 2 && unidade(de) in 0xdc00..0xdfff) de += 2
                if (ate >= 2 && ate + 2 <= bytes.size && unidade(ate - 2) in 0xd800..0xdbff) ate += 2
                String(bytes, de, ate - de, if (disposicao.bigEndian) Charsets.UTF_16BE else Charsets.UTF_16LE)
            }
            else -> {
                ate -= ate % 4
                String(bytes, de, ate - de, charset(if (disposicao.bigEndian) "UTF-32BE" else "UTF-32LE"))
            }
        }
    }
}
