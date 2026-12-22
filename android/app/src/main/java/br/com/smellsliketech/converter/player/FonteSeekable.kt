package br.com.smellsliketech.converter.player

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class LimiteDaFonteDoPlayer : IOException()

internal class FontesSeekableDoPlayer(context: Context) {
    private val resolver = context.contentResolver
    private val cache = File(context.cacheDir, "slt-player-sources")
    private var limpouCache = false

    suspend fun abrir(uri: Uri, sinal: CancellationSignal, progresso: (Long) -> Unit, consumir: (AssetFileDescriptor) -> Unit) = withContext(Dispatchers.IO) {
        if (uri.scheme != "content" || uri.authority.isNullOrEmpty()) throw FileNotFoundException()
        if (!limpouCache) {
            cache.listFiles { arquivo -> arquivo.name.startsWith("player-") && arquivo.name.endsWith(".tmp") }
                ?.forEach { it.delete() }
            limpouCache = true
        }
        val fonte = resolver.openAssetFileDescriptor(uri, "r", sinal) ?: throw FileNotFoundException()
        fonte.use {
            if (posicionavel(it)) {
                withContext(Dispatchers.Main.immediate) { consumir(it) }
            } else {
                if (it.declaredLength > LIMITE || !cache.isDirectory && !cache.mkdirs()) throw LimiteDaFonteDoPlayer()
                val copia = File.createTempFile("player-", ".tmp", cache)
                try {
                    copiar(it, copia, progresso)
                    val descritor = ParcelFileDescriptor.open(copia, ParcelFileDescriptor.MODE_READ_ONLY)
                    AssetFileDescriptor(descritor, 0, copia.length()).use { pronto ->
                        withContext(Dispatchers.Main.immediate) { consumir(pronto) }
                    }
                } finally {
                    // MediaPlayer retém o descritor de leitura depois de setDataSource.
                    copia.delete()
                }
            }
        }
    }

    private fun posicionavel(fonte: AssetFileDescriptor): Boolean = try {
        Os.lseek(fonte.fileDescriptor, 0, OsConstants.SEEK_CUR)
        true
    } catch (erro: ErrnoException) {
        if (erro.errno != OsConstants.ESPIPE && erro.errno != OsConstants.EINVAL) throw erro
        false
    }

    private suspend fun copiar(fonte: AssetFileDescriptor, destino: File, progresso: (Long) -> Unit) {
        val contexto = currentCoroutineContext()
        val espera = arrayOf(StructPollfd().apply {
            fd = fonte.fileDescriptor
            events = OsConstants.POLLIN.toShort()
        })
        fonte.createInputStream().use { entrada ->
            destino.outputStream().buffered().use { saida ->
                val bloco = ByteArray(64 * 1024)
                var bytes = 0L
                var proximaAtualizacao = 0L
                var ultimaLeitura = SystemClock.elapsedRealtime()
                while (true) {
                    contexto.ensureActive()
                    if (Os.poll(espera, 250) == 0) {
                        if (SystemClock.elapsedRealtime() - ultimaLeitura > 30_000) throw IOException()
                        continue
                    }
                    val lido = entrada.read(bloco)
                    if (lido < 0) {
                        fonte.parcelFileDescriptor.checkError()
                        break
                    }
                    if (lido == 0) continue
                    if (bytes + lido > LIMITE) throw LimiteDaFonteDoPlayer()
                    if (bytes >= proximaAtualizacao) {
                        if (cache.usableSpace < RESERVA + INTERVALO) throw LimiteDaFonteDoPlayer()
                        withContext(Dispatchers.Main.immediate) { progresso(bytes) }
                        proximaAtualizacao = bytes + INTERVALO
                    }
                    saida.write(bloco, 0, lido)
                    bytes += lido
                    ultimaLeitura = SystemClock.elapsedRealtime()
                }
            }
        }
    }

    private companion object {
        const val LIMITE = 512L * 1024 * 1024
        const val RESERVA = 64L * 1024 * 1024
        const val INTERVALO = 4L * 1024 * 1024
    }
}
