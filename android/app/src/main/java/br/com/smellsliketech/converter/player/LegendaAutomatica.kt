package br.com.smellsliketech.converter.player

import android.content.Context
import android.net.Uri
import br.com.smellsliketech.converter.conversao.Entrada
import br.com.smellsliketech.converter.conversao.Legenda
import br.com.smellsliketech.converter.conversao.Midia
import br.com.smellsliketech.converter.conversao.ModeloWhisper
import br.com.smellsliketech.converter.conversao.ModelosWhisper
import br.com.smellsliketech.converter.conversao.Opcoes
import br.com.smellsliketech.converter.conversao.Tipo
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Legenda automática do Player: o Whisper do Converter transcreve no aparelho e o resultado
 * fica num cache pela impressão digital do arquivo, do modelo e do idioma. Abrir o mesmo vídeo
 * de novo carrega a legenda pronta, sem transcrever outra vez. O original nunca é alterado.
 */
internal object LegendaAutomatica {
    private const val PONTA = 1 shl 20
    private const val LIMITE_DO_CACHE = 64

    /**
     * Mesma fórmula nos três aplicativos (ver `fixtures/player/asr/impressao.json`): SHA-256 de
     * "slt-player-asr-v1", tamanho, modelo e idioma, seguidos do primeiro e do último MiB do arquivo.
     */
    fun impressao(tamanho: Long, modelo: String, idioma: String, abrir: () -> InputStream): String {
        val sha = MessageDigest.getInstance("SHA-256")
        sha.update("slt-player-asr-v1\n$tamanho\n$modelo\n$idioma\n".toByteArray())
        abrir().use { entrada ->
            val inicio = minOf(tamanho, PONTA.toLong()).toInt()
            sha.update(entrada.lerExatamente(inicio))
            val fim = minOf(tamanho - inicio, PONTA.toLong()).toInt()
            if (fim > 0) {
                var pular = tamanho - inicio - fim
                while (pular > 0) {
                    val pulados = entrada.skip(pular)
                    if (pulados <= 0) { if (entrada.read() < 0) error("arquivo menor que o informado"); pular-- } else pular -= pulados
                }
                sha.update(entrada.lerExatamente(fim))
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    private fun InputStream.lerExatamente(quantidade: Int): ByteArray {
        val bytes = ByteArray(quantidade)
        var lidos = 0
        while (lidos < quantidade) {
            val n = read(bytes, lidos, quantidade - lidos)
            if (n < 0) error("arquivo menor que o informado")
            lidos += n
        }
        return bytes
    }

    private fun pasta(context: Context) = File(context.filesDir, "player/legendas-automaticas").apply { mkdirs() }

    fun modelosInstalados(context: Context): List<ModeloWhisper> = ModeloWhisper.entries.filter { ModelosWhisper.instalado(context, it) }

    suspend fun chave(context: Context, uri: Uri, modelo: ModeloWhisper, idioma: String): String = withContext(Dispatchers.IO) {
        val tamanho = context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }?.takeIf { it >= 0 }
            ?: throw ErroDeLegenda("Não foi possível ler o arquivo para a legenda automática.")
        impressao(tamanho, modelo.id, idioma) { requireNotNull(context.contentResolver.openInputStream(uri)) }
    }

    /** Legenda já transcrita para esta combinação, se houver. */
    suspend fun doCache(context: Context, chave: String): String? = withContext(Dispatchers.IO) {
        File(pasta(context), "$chave.srt").takeIf { it.isFile }?.let { arquivo ->
            arquivo.setLastModified(System.currentTimeMillis())
            arquivo.readText()
        }
    }

    suspend fun transcrever(
        context: Context, fonte: Fonte, modelo: ModeloWhisper, idioma: String, chave: String,
        aoAvancar: (Int) -> Unit, aoEstimar: (Int?) -> Unit,
    ): String {
        val tamanho = withContext(Dispatchers.IO) { context.contentResolver.openFileDescriptor(fonte.uri, "r")?.use { it.statSize } ?: -1L }
        val tipo = if (fonte.formato shr 8 == 2) Tipo.VIDEO else Tipo.AUDIO
        val transcricao = Midia.transcrever(context, Entrada(fonte.uri, fonte.nome, tipo, tamanho),
            Opcoes(formato = "srt", modelo = modelo.id, idioma = idioma), aoAvancar, aoEstimar)
        val srt = Legenda.gravar(transcricao.trechos, "srt")
        withContext(Dispatchers.IO) {
            val pasta = pasta(context)
            val temporario = File(pasta, "$chave.srt.parcial")
            temporario.writeText(srt)
            if (!temporario.renameTo(File(pasta, "$chave.srt"))) { temporario.delete(); return@withContext }
            // Guarda só as 64 legendas usadas mais recentemente.
            pasta.listFiles { arquivo -> arquivo.name.endsWith(".srt") }?.sortedByDescending { it.lastModified() }
                ?.drop(LIMITE_DO_CACHE)?.forEach { it.delete() }
        }
        return srt
    }
}
