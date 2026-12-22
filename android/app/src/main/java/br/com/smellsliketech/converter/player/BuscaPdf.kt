package br.com.smellsliketech.converter.player

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.StringWriter
import java.text.Normalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val buscaPdf = Mutex()
private val espacosPdf = Regex("[\\s\\p{Z}]+")

internal suspend fun buscarNoPdf(contexto: Context, uri: Uri, consulta: String): List<Int> = withContext(Dispatchers.IO) {
    val termo = Normalizer.normalize(consulta, Normalizer.Form.NFKC).replace(espacosPdf, " ").trim()
    if (termo.isEmpty()) return@withContext emptyList()
    buscaPdf.withLock {
        PDFBoxResourceLoader.init(contexto.applicationContext)
        val fonte = requireNotNull(contexto.contentResolver.openFileDescriptor(uri, "r"))
        ParcelFileDescriptor.AutoCloseInputStream(fonte).use { fluxo ->
            require(fonte.statSize in 1..64L * 1024 * 1024)
            val memoria = MemoryUsageSetting.setupMixed(8L * 1024 * 1024, 128L * 1024 * 1024).setTempDir(contexto.cacheDir)
            PDDocument.load(fluxo, memoria).use { documento ->
                val resultados = mutableListOf<Int>()
                val pagina = StringWriter()
                val leitor = object : PDFTextStripper() {
                    override fun processPage(page: PDPage) {
                        ensureActive()
                        pagina.buffer.setLength(0)
                        super.processPage(page)
                        val texto = Normalizer.normalize(pagina.toString(), Normalizer.Form.NFKC)
                        if (texto.replace(espacosPdf, " ").contains(termo, ignoreCase = true)) resultados.add(currentPageNo)
                    }
                }
                leitor.sortByPosition = true
                leitor.writeText(documento, pagina)
                resultados
            }
        }
    }
}

/** Texto de uma página (1-based) para selecionar e copiar. Usa o mesmo leitor da busca. */
internal suspend fun textoDaPaginaPdf(contexto: Context, uri: Uri, pagina: Int): String = withContext(Dispatchers.IO) {
    buscaPdf.withLock {
        PDFBoxResourceLoader.init(contexto.applicationContext)
        val fonte = requireNotNull(contexto.contentResolver.openFileDescriptor(uri, "r"))
        ParcelFileDescriptor.AutoCloseInputStream(fonte).use { fluxo ->
            require(fonte.statSize in 1..64L * 1024 * 1024)
            val memoria = MemoryUsageSetting.setupMixed(8L * 1024 * 1024, 128L * 1024 * 1024).setTempDir(contexto.cacheDir)
            PDDocument.load(fluxo, memoria).use { documento ->
                require(pagina in 1..documento.numberOfPages)
                val leitor = PDFTextStripper().apply {
                    sortByPosition = true
                    startPage = pagina
                    endPage = pagina
                }
                leitor.getText(documento).trim()
            }
        }
    }
}

/**
 * Letras da página (1-based) com a caixa de cada uma, normalizada ao tamanho da página, na ordem
 * de leitura: é o que a seleção por arraste usa sobre a imagem da página.
 */
internal suspend fun glifosDaPaginaPdf(contexto: Context, uri: Uri, pagina: Int): List<GlifoDoPdf> = withContext(Dispatchers.IO) {
    buscaPdf.withLock {
        PDFBoxResourceLoader.init(contexto.applicationContext)
        val fonte = requireNotNull(contexto.contentResolver.openFileDescriptor(uri, "r"))
        ParcelFileDescriptor.AutoCloseInputStream(fonte).use { fluxo ->
            require(fonte.statSize in 1..64L * 1024 * 1024)
            val memoria = MemoryUsageSetting.setupMixed(8L * 1024 * 1024, 128L * 1024 * 1024).setTempDir(contexto.cacheDir)
            PDDocument.load(fluxo, memoria).use { documento ->
                require(pagina in 1..documento.numberOfPages)
                val glifos = mutableListOf<GlifoDoPdf>()
                val leitor = object : PDFTextStripper() {
                    override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
                        for (letra in textPositions) {
                            val largura = letra.pageWidth.takeIf { it > 0f } ?: continue
                            val altura = letra.pageHeight.takeIf { it > 0f } ?: continue
                            val h = maxOf(letra.heightDir, letra.fontSizeInPt * 0.7f, 1f)
                            val t = letra.unicode ?: continue
                            if (t.isEmpty()) continue
                            glifos += GlifoDoPdf(t, (letra.xDirAdj / largura).toDouble(), ((letra.yDirAdj - h) / altura).toDouble(),
                                (maxOf(letra.widthDirAdj, 0.5f) / largura).toDouble(), (h / altura).toDouble())
                        }
                    }
                }
                leitor.sortByPosition = true
                leitor.startPage = pagina
                leitor.endPage = pagina
                leitor.writeText(documento, StringWriter())
                glifos
            }
        }
    }
}

/** Imprime o PDF original pelo serviço de impressão do Android; nada é convertido. */
internal fun imprimirPdf(contexto: Context, uri: Uri, nome: String) {
    val gerenciador = contexto.getSystemService(Context.PRINT_SERVICE) as android.print.PrintManager
    gerenciador.print(nome, object : android.print.PrintDocumentAdapter() {
        override fun onLayout(
            antigo: android.print.PrintAttributes?, novo: android.print.PrintAttributes?, cancelar: android.os.CancellationSignal?,
            resposta: LayoutResultCallback, extras: android.os.Bundle?,
        ) {
            if (cancelar?.isCanceled == true) { resposta.onLayoutCancelled(); return }
            resposta.onLayoutFinished(android.print.PrintDocumentInfo.Builder(nome)
                .setContentType(android.print.PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), true)
        }

        override fun onWrite(
            paginas: Array<out android.print.PageRange>?, destino: ParcelFileDescriptor, cancelar: android.os.CancellationSignal?,
            resposta: WriteResultCallback,
        ) {
            try {
                requireNotNull(contexto.contentResolver.openInputStream(uri)).use { entrada ->
                    java.io.FileOutputStream(destino.fileDescriptor).use { saida -> entrada.copyTo(saida) }
                }
                if (cancelar?.isCanceled == true) resposta.onWriteCancelled()
                else resposta.onWriteFinished(arrayOf(android.print.PageRange.ALL_PAGES))
            } catch (erro: Exception) {
                resposta.onWriteFailed(erro.message)
            }
        }
    }, null)
}

/** Texto do PDF inteiro, página a página, para abrir no editor de documentos. */
internal suspend fun textoDoPdf(contexto: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    buscaPdf.withLock {
        PDFBoxResourceLoader.init(contexto.applicationContext)
        val fonte = requireNotNull(contexto.contentResolver.openFileDescriptor(uri, "r"))
        ParcelFileDescriptor.AutoCloseInputStream(fonte).use { fluxo ->
            require(fonte.statSize in 1..64L * 1024 * 1024)
            val memoria = MemoryUsageSetting.setupMixed(8L * 1024 * 1024, 128L * 1024 * 1024).setTempDir(contexto.cacheDir)
            PDDocument.load(fluxo, memoria).use { documento ->
                val leitor = PDFTextStripper().apply { sortByPosition = true; pageEnd = "\n\n" }
                leitor.getText(documento).trim()
            }
        }
    }
}
