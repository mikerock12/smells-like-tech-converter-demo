package br.com.smellsliketech.converter.figurinhas

import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import br.com.smellsliketech.converter.conversao.ErroDeConversao
import br.com.smellsliketech.converter.conversao.ffmpeg.Ffmpeg
import br.com.smellsliketech.converter.estudio.Openverse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * O som da figurinha no editor: escolher da galeria, sortear um efeito sonoro livre do
 * catálogo revisado (Openverse/Wikimedia Commons, CC0), gravar no microfone e ouvir com os
 * efeitos. Tudo no celular; só o sorteio consulta o catálogo público do site.
 *
 * O arquivo bruto nunca é alterado: os efeitos são reaplicados a cada prévia e na gravação
 * do projeto, como o resto do editor.
 */
class SomDoEditor(private val contexto: Context) {
    private val pasta get() = File(contexto.cacheDir, "som-da-figurinha").apply { mkdirs() }
    private var gravador: MediaRecorder? = null
    private var gravacao: File? = null
    private var tocador: MediaPlayer? = null

    /** O bruto de trabalho (cópia no cache) e a duração dele, em segundos. */
    data class Bruto(val arquivo: File, val segundos: Double)

    suspend fun daGaleria(uri: Uri): Bruto = withContext(Dispatchers.IO) {
        val nome = contexto.contentResolver.getType(uri)?.substringAfter('/')?.let { tipo ->
            when {
                "mpeg" in tipo || "mp3" in tipo -> "mp3"; "ogg" in tipo || "opus" in tipo -> "ogg"; "wav" in tipo -> "wav"
                "flac" in tipo -> "flac"; "aac" in tipo -> "aac"; else -> "m4a"
            }
        } ?: "m4a"
        val destino = File(pasta, "som-${UUID.randomUUID().toString().take(12)}.$nome")
        contexto.contentResolver.openInputStream(uri)?.use { entrada ->
            destino.outputStream().use { saida ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val lidos = entrada.read(buffer)
                    if (lidos < 0) break
                    total += lidos
                    if (total > 40L * 1024 * 1024) throw ErroDeConversao("O áudio passa de 40 MB. Escolha um trecho menor.")
                    saida.write(buffer, 0, lidos)
                }
            }
        } ?: throw ErroDeConversao("Não deu para abrir o áudio escolhido.")
        Bruto(destino, duracao(destino))
    }

    /** Um efeito sonoro livre sorteado do catálogo revisado, com o crédito da licença. */
    suspend fun aleatorio(): Pair<Bruto, String> {
        val pagina = (1..3).random()
        val lista = Openverse.buscar("sound_effect", "", pagina).getJSONArray("resultados")
        if (lista.length() == 0) throw ErroDeConversao("O catálogo de sons livres não respondeu agora.")
        val item = lista.getJSONObject((0 until lista.length()).random())
        val (arquivo, fonte) = Openverse.baixar("sound_effect", item.getString("id"), pasta) {}
        val destino = File(pasta, "som-${UUID.randomUUID().toString().take(12)}.${arquivo.extension}")
        withContext(Dispatchers.IO) { if (!arquivo.renameTo(destino)) arquivo.copyTo(destino, overwrite = true) }
        val credito = listOf(fonte.optString("titulo"), fonte.optString("autor"), fonte.optString("licenca")).filter { it.isNotBlank() }.joinToString(" · ")
        return Bruto(destino, duracao(destino)) to credito.ifBlank { "Efeito sonoro livre do Wikimedia Commons" }
    }

    /** Começa a gravar no microfone (a tela pede a permissão antes). */
    fun comecarGravacao() {
        pararTudo()
        val destino = File(pasta, "som-${UUID.randomUUID().toString().take(12)}.m4a")
        @Suppress("DEPRECATION")
        val novo = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(contexto) else MediaRecorder()
        novo.setAudioSource(MediaRecorder.AudioSource.MIC)
        novo.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        novo.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        novo.setAudioSamplingRate(48_000)
        novo.setAudioEncodingBitRate(128_000)
        novo.setMaxDuration((SomDaFigurinha.DURACAO_MAX * 1000).toInt() + 500)
        novo.setOutputFile(destino.absolutePath)
        novo.prepare()
        novo.start()
        gravador = novo
        gravacao = destino
    }

    val gravando: Boolean get() = gravador != null

    fun pararGravacao(): Bruto? {
        val atual = gravador ?: return null
        gravador = null
        val arquivo = gravacao.also { gravacao = null } ?: return null
        return runCatching { atual.stop(); atual.release(); Bruto(arquivo, duracao(arquivo)) }
            .getOrElse { atual.release(); arquivo.delete(); null }
    }

    /** A prévia e o pacote usam o mesmo corte e a mesma codificação. */
    suspend fun processar(bruto: File, som: SomDaFigurinha, laco: Double? = null,
        destino: File = File(pasta, "previa-${UUID.randomUUID()}.opus")): File {
        Ffmpeg.executar(contexto, EdicaoDoSom.comando(bruto.absolutePath, destino.absolutePath, som, laco), laco ?: EdicaoDoSom.duracaoFinal(som))
        if (!destino.isFile || destino.length() == 0L) throw ErroDeConversao("O som não saiu. Tente outro trecho ou outro efeito.")
        if (destino.length() > SomDaFigurinha.MAX_BYTES) throw ErroDeConversao("O som ficou grande demais para a figurinha. Use um trecho menor.")
        return destino
    }

    suspend fun exportar(bruto: File, som: SomDaFigurinha, laco: Double? = null): ByteArray = withContext(Dispatchers.IO) {
        val arquivo = File.createTempFile("figurinha-", ".opus", pasta)
        try {
            processar(bruto, som, laco, arquivo).readBytes().also { OpusDaFigurinha.validar(it) }
        } finally {
            arquivo.delete()
        }
    }

    suspend fun ouvir(bruto: File, som: SomDaFigurinha, laco: Double? = null) {
        val previa = processar(bruto, som, laco)
        withContext(Dispatchers.Main) {
            pararTocador()
            tocador = MediaPlayer().apply {
                setDataSource(previa.absolutePath)
                setOnCompletionListener { it.release(); if (tocador === it) tocador = null; previa.delete() }
                prepare()
                start()
            }
        }
    }

    fun pararTocador() {
        tocador?.runCatching { stop(); release() }
        tocador = null
    }

    fun pararTudo() {
        pararTocador()
        gravador?.runCatching { stop() }
        gravador?.release()
        gravador = null
        gravacao?.delete()
        gravacao = null
    }

    fun limpar() {
        pararTudo()
        pasta.listFiles()?.forEach { it.delete() }
    }

    /** O vídeo tem uma trilha de áudio? */
    fun temAudio(arquivo: File): Boolean = runCatching {
        val m = MediaMetadataRetriever()
        try {
            m.setDataSource(arquivo.absolutePath)
            m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
        } finally { m.release() }
    }.getOrDefault(false)

    fun duracao(arquivo: File): Double = runCatching {
        // MediaMetadataRetriever só é AutoCloseable a partir da API 29 (o app vai desde a 28).
        val m = MediaMetadataRetriever()
        try {
            m.setDataSource(arquivo.absolutePath)
            (m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0
        } finally { m.release() }
    }.getOrDefault(0.0).takeIf { it > 0 } ?: SomDaFigurinha.DURACAO_PADRAO
}
