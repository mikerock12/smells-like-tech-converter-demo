package br.com.smellsliketech.converter.documento

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import br.com.smellsliketech.converter.IdiomaDoApp
import br.com.smellsliketech.converter.JanelaDoApp
import br.com.smellsliketech.converter.player.textoDoDocumento
import br.com.smellsliketech.converter.player.textoDoPdf
import br.com.smellsliketech.converter.traduz
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Editor de documentos do Android: o mesmo editor do site e do Windows (assets/editor-documento,
 * gerado de lib/documento), numa WebView sem rede. Esta tela só abre, salva e imprime os arquivos
 * pedidos pela página, sempre pelo seletor do sistema.
 */
class EditorDeDocumentoActivity : ComponentActivity() {
    companion object {
        private const val LIMITE = 32 * 1024 * 1024
        private const val EXTRA_NOME = "nome"

        /** Abre o editor com o documento do Player (ou vazio, sem [uri]). */
        fun abrir(contexto: Context, uri: Uri? = null, nome: String = "") {
            val intent = Intent(contexto, EditorDeDocumentoActivity::class.java).putExtra(EXTRA_NOME, nome)
            if (uri != null) intent.setDataAndType(uri, contexto.contentResolver.getType(uri)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            contexto.startActivity(intent)
        }
    }

    @androidx.annotation.VisibleForTesting internal lateinit var web: WebView
    private var inicial = ""
    private var sujo = false
    private var salvando: Pair<Int, ByteArray>? = null
    private var escolhendo: Int? = null
    private var impressao: WebView? = null

    private val criar = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { resultado ->
        val (id, bytes) = salvando ?: return@registerForActivityResult
        salvando = null
        val destino = resultado.data?.data
        if (destino == null) { responder(id, ok = false, erro = "cancelado"); return@registerForActivityResult }
        lifecycleScope.launch {
            val erro = withContext(Dispatchers.IO) {
                runCatching { requireNotNull(contentResolver.openOutputStream(destino, "wt")).use { it.write(bytes) } }.exceptionOrNull()
            }
            responder(id, ok = erro == null, erro = erro?.let { traduz("Não deu para salvar o arquivo.") })
        }
    }

    private val abrirArquivo = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = escolhendo ?: return@registerForActivityResult
        escolhendo = null
        if (uri == null) { responder(id, ok = false); return@registerForActivityResult }
        lifecycleScope.launch {
            val m = runCatching { withContext(Dispatchers.IO) { mensagemDoArquivo(uri, nomeDe(uri)) } }.getOrNull()
            if (m == null) responder(id, ok = false, erro = traduz("Não deu para abrir este documento."))
            else { m.put("tipo", "resposta").put("id", id).put("ok", true); enviar(m) }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        JanelaDoApp.preparar(window)
        val moldura = FrameLayout(this)
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = false
            settings.allowContentAccess = false
            settings.allowFileAccess = false
            settings.blockNetworkLoads = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            setBackgroundColor(0xFF0F1115.toInt())
            webViewClient = object : WebViewClient() {
                // Nenhum link sai do editor.
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            }
            addJavascriptInterface(Ponte(), "SltDocumentos")
        }
        moldura.addView(web)
        ViewCompat.setOnApplyWindowInsetsListener(moldura) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(moldura)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!sujo) { finish(); return }
                AlertDialog.Builder(this@EditorDeDocumentoActivity)
                    .setTitle(traduz("Sair sem salvar?"))
                    .setMessage(traduz("As mudanças deste documento ainda não foram salvas."))
                    .setPositiveButton(traduz("Sair sem salvar")) { _, _ -> finish() }
                    .setNegativeButton(traduz("Continuar editando"), null)
                    .show()
            }
        })
        val uri = intent.data
        lifecycleScope.launch {
            if (uri != null) {
                val nome = intent.getStringExtra(EXTRA_NOME).orEmpty().ifBlank { nomeDe(uri) }
                inicial = runCatching { withContext(Dispatchers.IO) { mensagemDoArquivo(uri, nome)?.toString() } }.getOrNull().orEmpty()
            }
            web.loadUrl("file:///android_asset/editor-documento/index.html")
        }
    }

    override fun onDestroy() {
        impressao?.destroy()
        web.destroy()
        super.onDestroy()
    }

    /** O arquivo como a página espera: bytes em base64 e, para PDF e formatos do Office antigos, o texto extraído. */
    private suspend fun mensagemDoArquivo(uri: Uri, nome: String): JSONObject? {
        val bytes = requireNotNull(contentResolver.openInputStream(uri)).use { fluxo ->
            val saida = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = fluxo.read(buffer)
                if (n < 0) break
                saida.write(buffer, 0, n)
                if (saida.size() > LIMITE) return null
            }
            saida.toByteArray()
        }
        val ext = nome.substringAfterLast('.', "").lowercase()
        val texto = when (ext) {
            "sltdoc", "docx", "txt", "md", "markdown", "json" -> null
            "pdf" -> runCatching { textoDoPdf(this, uri) }.getOrNull()
            else -> runCatching { textoDoDocumento(this, uri) }.getOrNull()
        }
        return JSONObject().put("nome", nome).put("dados", Base64.encodeToString(bytes, Base64.NO_WRAP)).apply { if (texto != null) put("texto", texto) }
    }

    private fun nomeDe(uri: Uri): String =
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "documento"

    private fun responder(id: Int, ok: Boolean, erro: String? = null) =
        enviar(JSONObject().put("tipo", "resposta").put("id", id).put("ok", ok).apply { if (erro != null) put("erro", erro) })

    private fun enviar(m: JSONObject) {
        web.evaluateJavascript("window.sltDocumentoResposta(${JSONObject.quote(m.toString())})", null)
    }

    private fun receber(m: JSONObject) {
        val id = m.optInt("id", -1)
        when (m.optString("tipo")) {
            "mudou" -> sujo = m.optBoolean("ok")
            "salvar" -> {
                val bytes = runCatching { Base64.decode(m.optString("dados"), Base64.DEFAULT) }.getOrNull()
                if (bytes == null) { responder(id, ok = false); return }
                salvando = id to bytes
                criar.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(m.optString("texto", "application/octet-stream")).putExtra(Intent.EXTRA_TITLE, m.optString("nome", "documento")))
            }
            "escolher" -> {
                escolhendo = id
                abrirArquivo.launch(arrayOf(
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/msword", "application/pdf",
                    "application/vnd.oasis.opendocument.text", "application/rtf", "text/*", "application/json", "application/octet-stream"))
            }
            "imprimir" -> imprimir(m.optString("texto"), m.optString("nome").ifBlank { traduz("Documento") })
        }
    }

    /** Impressão pelo serviço do Android, que também salva em PDF. */
    private fun imprimir(html: String, titulo: String) {
        impressao?.destroy()
        impressao = WebView(this).apply {
            settings.blockNetworkLoads = true
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String?) {
                    val gerente = getSystemService(PrintManager::class.java) ?: return
                    gerente.print(titulo, view.createPrintDocumentAdapter(titulo), PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build())
                }
            }
            loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
        }
    }

    private inner class Ponte {
        @JavascriptInterface fun enviar(json: String) {
            val m = runCatching { JSONObject(json) }.getOrNull() ?: return
            runOnUiThread { if (!isFinishing) receber(m) }
        }
        @JavascriptInterface fun arquivoInicial(): String = inicial
        @JavascriptInterface fun idioma(): String = IdiomaDoApp.atual
    }
}
