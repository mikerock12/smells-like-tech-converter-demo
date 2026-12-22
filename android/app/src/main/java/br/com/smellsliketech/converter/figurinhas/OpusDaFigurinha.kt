package br.com.smellsliketech.converter.figurinhas

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Perfil Ogg Opus gerado pelo editor. A última página inclui o atraso inicial do encoder. */
internal object OpusDaFigurinha {
    fun validar(bytes: ByteArray) {
        val erro = "Som inválido ou com mais de 10 s. Edite o som da figurinha e salve de novo."
        require(bytes.size in 1..SomDaFigurinha.MAX_BYTES) { erro }
        val dados = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 0
        var pagina = 0
        var atraso = 0
        var fim = false
        while (pos < bytes.size) {
            require(!fim && pos + 27 <= bytes.size && dados.getInt(pos) == 0x5367674f &&
                bytes[pos + 4].toInt() == 0 && dados.getInt(pos + 14) == dados.getInt(14) &&
                dados.getInt(pos + 18) == pagina) { erro }
            val segmentos = bytes[pos + 26].toInt() and 255
            val inicio = pos + 27 + segmentos
            require(inicio <= bytes.size) { erro }
            var limite = inicio
            for (k in pos + 27 until inicio) limite += bytes[k].toInt() and 255
            require(limite <= bytes.size) { erro }
            if (pagina == 0) {
                require(limite - inicio >= 19 && String(bytes, inicio, 8, Charsets.US_ASCII) == "OpusHead") { erro }
                atraso = dados.getShort(inicio + 10).toInt() and 65535
            }
            if (pagina == 1) {
                require(limite - inicio >= 8 && String(bytes, inicio, 8, Charsets.US_ASCII) == "OpusTags") { erro }
            }
            fim = bytes[pos + 5].toInt() and 4 != 0
            if (fim) {
                val amostras = dados.getLong(pos + 6)
                require(pagina >= 2 && amostras > atraso &&
                    amostras <= atraso + SomDaFigurinha.TAXA * SomDaFigurinha.DURACAO_MAX) { erro }
            }
            pos = limite
            pagina++
        }
        require(fim) { erro }
    }
}
