package br.com.smellsliketech.converter.player

import android.content.Context
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val janelaDoCapitulo = 2 * 1024 * 1024
internal data class CapituloDoPlayer(val posicao: Long, val titulo: String)

internal suspend fun lerCapitulos(contexto: Context, fonte: Fonte): List<CapituloDoPlayer> = withContext(Dispatchers.IO) {
    val resolver = contexto.contentResolver
    val leitura = resolver.openAssetFileDescriptor(fonte.uri, "r") ?: return@withContext emptyList()
    val (longura, cabeca) = leitura.use {
        it.length to it.createInputStream().use { input -> input.readBounded(janelaDoCapitulo) }
    }
    val mkv = cabeca.take(4).map { it.toInt() and 255 } == listOf(0x1a, 0x45, 0xdf, 0xa3)
    if (!mkv && (cabeca.size < 8 || String(cabeca, 4, 4, Charsets.US_ASCII) != "ftyp")) return@withContext emptyList()
    var texto = PlayerNative.readChapters(cabeca, mkv)?.toString(Charsets.UTF_8).orEmpty()
    if (texto.isEmpty() && !mkv && longura > janelaDoCapitulo) {
        resolver.openAssetFileDescriptor(fonte.uri, "r")?.use { arquivo ->
            arquivo.createInputStream().use { entrada ->
                if (entrada.pularAte(longura - janelaDoCapitulo)) {
                    texto = PlayerNative.readChapters(entrada.readBounded(janelaDoCapitulo), false)?.toString(Charsets.UTF_8).orEmpty()
                }
            }
        }
    }
    texto.lineSequence().mapNotNull { linha ->
        val separador = linha.indexOf('\t')
        if (separador < 0) null else linha.substring(0, separador).toLongOrNull()?.let { ms ->
            CapituloDoPlayer(ms / 1000, linha.substring(separador + 1))
        }
    }.toList()
}

private fun InputStream.pularAte(total: Long): Boolean {
    var falta = total
    while (falta > 0) {
        val pulado = skip(falta)
        if (pulado <= 0) return false
        falta -= pulado
    }
    return true
}
