package br.com.smellsliketech.converter.player

import android.content.Context
import android.net.Uri
import br.com.smellsliketech.converter.conversao.ErroDeConversao
import br.com.smellsliketech.converter.conversao.ffmpeg.Ffmpeg
import br.com.smellsliketech.converter.conversao.ffmpeg.Sondagem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Núcleo de reserva do SLT Player no Android, na mesma ideia do LAV no MPC-HC: quando o
 * decodificador do aparelho recusa o arquivo (WMV, ASF, FLV, RealMedia, AC3, AMR, APE...),
 * o FFmpeg do app lê o contêiner e prepara uma cópia que o Android toca. O que o aparelho já
 * decodifica é só copiado (sem perda e em segundos); o resto vira MPEG-4 de alta qualidade e
 * AAC, ou FLAC sem perdas quando é só áudio.
 */
internal object ReservaDoFfmpegNoPlayer {
    private val VIDEO_DO_ANDROID = setOf("h264", "hevc", "vp8", "vp9", "av1", "mpeg4", "h263")
    private val AUDIO_DO_ANDROID = setOf("aac", "mp3", "opus", "vorbis", "flac")

    /** O codec da primeira trilha do tipo em `ffmpeg -i` ("Video: h264 (High) ..."), sem a capa do disco. */
    internal fun codec(saida: String, tipo: String): String? = saida.lines()
        .firstOrNull { "Stream #" in it && "$tipo:" in it && "attached pic" !in it }
        ?.substringAfter("$tipo:")?.trim()?.split(' ', ',', '(')?.firstOrNull()?.lowercase()?.takeIf { it.isNotEmpty() }

    /** Os codecs de todas as trilhas de áudio, na ordem do arquivo. */
    internal fun codecsDeAudio(saida: String): List<String?> = saida.lines().filter { "Stream #" in it && "Audio:" in it }.map { codec(it, "Audio") }

    /** Os argumentos do FFmpeg para a cópia tocável. `recodificar` ignora o que o aparelho diz decodificar. */
    internal fun argumentos(entrada: String, saida: String, descricao: String, recodificar: Boolean): List<String> {
        val sondagem = Sondagem.ler(descricao)
        val video = codec(descricao, "Video")
        // Todas as faixas vão para a cópia, para o menu de áudio continuar completo.
        val audios = codecsDeAudio(descricao).flatMapIndexed { i, codec ->
            if (!recodificar && codec in AUDIO_DO_ANDROID) listOf("-c:a:$i", "copy") else listOf("-c:a:$i", "aac", "-b:a:$i", "192k")
        }
        val base = listOf("-hide_banner", "-nostdin", "-y", "-progress", "pipe:1", "-nostats", "-i", entrada)
        val trilhas = if (sondagem.temVideo) {
            listOf("-map", "0:V:0", "-map", "0:a?", "-sn", "-dn") +
                (if (!recodificar && video in VIDEO_DO_ANDROID) listOf("-c:v", "copy")
                else listOf("-c:v", "mpeg4", "-q:v", "2", "-pix_fmt", "yuv420p")) + audios
        } else {
            listOf("-map", "0:a:0", "-vn", "-sn", "-dn", "-c:a", "flac")
        }
        return base + trilhas + saida
    }

    suspend fun preparar(context: Context, uri: Uri, recodificar: Boolean, aoAvancar: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val pasta = File(context.cacheDir, "slt-player-reserva").apply { mkdirs() }
        // Só uma cópia de reserva por vez: a anterior não serve mais.
        pasta.listFiles()?.forEach { it.delete() }
        val entrada = File.createTempFile("entrada-", ".bin", pasta)
        try {
            val fonte = context.contentResolver.openInputStream(uri) ?: throw ErroDeConversao("Não deu para ler o arquivo.")
            fonte.use { dados -> entrada.outputStream().use { dados.copyTo(it, 1 shl 16) } }
            val descricao = descrever(context, entrada)
            val sondagem = Sondagem.ler(descricao)
            if (!sondagem.temVideo && !sondagem.temAudio) throw ErroDeConversao("O FFmpeg não achou áudio nem vídeo neste arquivo.")
            val saida = File(pasta, if (sondagem.temVideo) "reserva.mkv" else "reserva.flac")
            Ffmpeg.executar(context, argumentos(entrada.absolutePath, saida.absolutePath, descricao, recodificar),
                sondagem.duracaoSegundos, aoAvancar = aoAvancar)
            saida
        } finally {
            entrada.delete()
        }
    }

    private suspend fun descrever(context: Context, arquivo: File): String {
        val programa = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        if (!programa.canExecute()) return ""
        val processo = ProcessBuilder(programa.absolutePath, "-hide_banner", "-nostdin", "-i", arquivo.absolutePath)
            .redirectErrorStream(true).start()
        return try {
            runInterruptible { processo.inputStream.bufferedReader().readText().also { processo.waitFor() } }
        } finally {
            if (processo.isAlive) processo.destroyForcibly()
        }
    }
}
