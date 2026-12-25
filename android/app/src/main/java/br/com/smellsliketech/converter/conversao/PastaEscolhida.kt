package br.com.smellsliketech.converter.conversao

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Os arquivos de uma pasta escolhida no seletor do Android, com as subpastas. */
object PastaEscolhida {
    private val NUMEROS = Regex("\\d+")
    private val PROIBIDOS = Regex("[\\\\/:*?\"<>|]")

    /** Só o que o app converte, na ordem dos nomes ("2" antes de "10"). Demora em pastas grandes: roda fora da tela. */
    suspend fun ler(context: Context, arvore: Uri, soAudio: Boolean): List<Entrada> = withContext(Dispatchers.IO) {
        val raiz = DocumentsContract.getTreeDocumentId(arvore)
        val nomeDaRaiz = context.contentResolver.query(DocumentsContract.buildDocumentUriUsingTree(arvore, raiz), arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty().limpo()
        val achados = mutableListOf<Entrada>()
        val fila = ArrayDeque(listOf(raiz to ""))
        while (fila.isNotEmpty() && achados.size < VolumeIgual.MAXIMO_DE_ARQUIVOS * 2) {
            ensureActive()
            val (pasta, caminho) = fila.removeFirst()
            val colunas = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
            context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(arvore, pasta), colunas, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0) ?: continue
                    val nome = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2)
                    val dentro = caminho + nome.limpo()
                    if (mime == Document.MIME_TYPE_DIR) {
                        if (!VolumeIgual.ficaDeFora("$dentro/x")) fila += id to "$dentro/"
                        continue
                    }
                    val tipo = Tipo.de(mime, nome) ?: continue
                    if (soAudio && tipo != Tipo.AUDIO || VolumeIgual.ficaDeFora(dentro)) continue
                    achados += Entrada(DocumentsContract.buildDocumentUriUsingTree(arvore, id), nome, tipo, if (cursor.isNull(3)) 0L else cursor.getLong(3), nomeDaRaiz.ifBlank { "Pasta" }, dentro)
                }
            }
        }
        achados.sortedBy { entrada -> NUMEROS.replace(entrada.dentro.lowercase()) { it.value.padStart(12, '0') } }.take(VolumeIgual.MAXIMO_DE_ARQUIVOS)
    }

    /** O nome vira pasta em Downloads: nada que o sistema de arquivos recuse ou que saia dela. */
    private fun String.limpo() = PROIBIDOS.replace(trim(), "_").let { if (it == "." || it == "..") "_" else it }
}
