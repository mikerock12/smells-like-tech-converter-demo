package br.com.smellsliketech.converter.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import br.com.smellsliketech.converter.conversao.Imagem
import br.com.smellsliketech.converter.imagem.AmpliadorSlti
import br.com.smellsliketech.converter.imagem.DocumentoDeImagem
import br.com.smellsliketech.converter.imagem.FonteImagem
import br.com.smellsliketech.converter.imagem.ProjetoImagem
import br.com.smellsliketech.converter.imagem.RemoverObjeto
import br.com.smellsliketech.converter.imagem.RetoquesDaImagem
import br.com.smellsliketech.converter.imagem.TemaDaColagem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** O maior lado da prévia na tela; a exportação desenha no tamanho do documento. */
private const val LADO_DA_PREVIA = 960

class EditorImagemModelo(app: Application) : AndroidViewModel(app) {
    var documento by mutableStateOf<JSONObject?>(null)
        private set
    var preview by mutableStateOf<Bitmap?>(null)
        private set
    var indice by mutableIntStateOf(0)
    var ocupado by mutableStateOf(false)
        private set
    var mensagem by mutableStateOf("")
        private set
    var operacao by mutableStateOf("")
        private set
    private var fontes = mapOf<String, FonteImagem>()
    private val anteriores = mutableStateListOf<String>()
    private val posteriores = mutableStateListOf<String>()
    val podeDesfazer get() = anteriores.isNotEmpty()
    val podeRefazer get() = posteriores.isNotEmpty()
    private val resolver get() = getApplication<Application>().contentResolver

    private fun tarefa(descricao: String = "Atualizando prévia…", acao: suspend () -> Unit) {
        if (ocupado) return
        ocupado = true
        operacao = descricao
        mensagem = ""
        viewModelScope.launch {
            try { acao() } catch (e: CancellationException) { throw e }
            catch (e: Exception) { mensagem = e.localizedMessage ?: "Não foi possível processar a imagem." }
            finally { ocupado = false }
        }
    }

    private fun nomeDaImagem(uri: Uri): String = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: "Imagem"

    private suspend fun mostrar(doc: JSONObject, midias: Map<String, FonteImagem>, selecionar: Int) {
        val pixels = withContext(Dispatchers.Default) { ProjetoImagem.render(doc, midias, LADO_DA_PREVIA) }
        fontes = midias
        documento = doc
        // A prévia antiga não é reciclada aqui: o Compose ainda pode desenhá-la neste quadro.
        preview = pixels
        indice = selecionar.coerceIn(0, (doc.getJSONArray("layers").length() - 1).coerceAtLeast(0))
    }

    fun abrir(uri: Uri) = tarefa("Abrindo imagem…") {
        val nome = withContext(Dispatchers.IO) { nomeDaImagem(uri) }
        if (nome.endsWith(".sltimage", ignoreCase = true)) {
            val (doc, bytes) = withContext(Dispatchers.IO) {
                resolver.openInputStream(uri)!!.use { ProjetoImagem.abrir(it) }
            }
            mostrar(doc, bytes, doc.getJSONArray("layers").length() - 1)
            anteriores.clear()
            posteriores.clear()
        } else {
            val f = withContext(Dispatchers.IO) {
                resolver.openInputStream(uri)!!.use { ProjetoImagem.fonte(ProjetoImagem.ler(it, 64 * 1024 * 1024)) }
            }
            val midias = fontes + (f.id to f)
            require(midias.values.sumOf { it.bitmap.width.toLong() * it.bitmap.height } <= 32L * 1024 * 1024 &&
                midias.values.sumOf { it.bytes.size.toLong() } <= 127L * 1024 * 1024) { "Projeto acima do limite de memória." }
            val doc = documento?.let { JSONObject(it.toString()) } ?: ProjetoImagem.novo(nome.substringBeforeLast('.'), f)
            val lista = doc.getJSONArray("layers")
            require(lista.length() < 64) { "O limite é de 64 camadas." }
            lista.put(ProjetoImagem.camada("foto", nome).put("asset", f.id))
            atualizar(doc, midias, lista.length() - 1)
        }
    }

    internal fun criarColagem(tema: TemaDaColagem, uris: List<Uri>) = tarefa("Montando colagem…") {
        require(uris.size == tema.espacos.size) { "Selecione ${tema.espacos.size} fotos para o tema ${tema.titulo}." }
        val novas = mutableMapOf<String, FonteImagem>()
        var aplicou = false
        try {
            val fotos = withContext(Dispatchers.IO) {
                uris.map { uri ->
                    val dados = resolver.openInputStream(uri)?.use { ProjetoImagem.ler(it, 64 * 1024 * 1024) }
                        ?: error("Não foi possível ler uma das fotos.")
                    val fonte = withContext(Dispatchers.Default) { ProjetoImagem.fonteDeColagem(dados) }
                    val existente = novas.putIfAbsent(fonte.id, fonte)
                    if (existente != null) fonte.bitmap.recycle()
                    nomeDaImagem(uri) to (existente ?: fonte)
                }
            }
            val doc = tema.documento(fotos)
            val fontesAnteriores = fontes
            mostrar(doc, novas.toMap(), doc.getJSONArray("layers").length() - 1)
            aplicou = true
            anteriores.clear()
            posteriores.clear()
            fontesAnteriores.values.forEach { it.bitmap.recycle() }
            mensagem = "Colagem criada. Selecione uma foto em Camadas para ajustá-la."
        } finally {
            if (!aplicou) {
                novas.values.forEach { it.bitmap.recycle() }
            }
        }
    }

    private suspend fun atualizar(doc: JSONObject, midias: Map<String, FonteImagem>, selecionar: Int) {
        val anterior = documento?.toString()
        mostrar(doc, midias, selecionar)
        if (anterior != null) {
            if (anteriores.size >= 50) anteriores.removeAt(0)
            anteriores.add(anterior)
        }
        posteriores.clear()
    }

    /** Muda a camada selecionada numa cópia do documento; o desenho confere o resultado. */
    fun editar(acao: (JSONObject) -> Unit) = tarefa {
        val doc = JSONObject(documento!!.toString())
        acao(doc.getJSONArray("layers").getJSONObject(indice))
        atualizar(doc, fontes, indice)
    }

    fun editar(chave: String, valor: Any) = editar { it.put(chave, valor) }

    fun documentoNovo(acao: (JSONObject) -> JSONObject, selecionar: Int = indice) = tarefa {
        atualizar(acao(JSONObject(documento!!.toString())), fontes, selecionar)
    }

    fun recortar(esquerda: Int, topo: Int, direita: Int, base: Int) = documentoNovo({ ProjetoImagem.recortar(it, esquerda, topo, direita, base) })

    fun girar() = documentoNovo({ DocumentoDeImagem.girar90(it) })

    fun fundo(cor: String?) = documentoNovo({ it.apply { getJSONObject("canvas").put("fundo", cor ?: JSONObject.NULL) } })

    private fun adicionar(c: JSONObject) {
        val doc = documento ?: return
        val quadro = doc.getJSONObject("canvas")
        val forma = c.optJSONObject("forma")
        val w = forma?.getDouble("largura") ?: 160.0
        val h = forma?.getDouble("altura") ?: 40.0
        c.put("x", Math.round(quadro.getInt("width") / 2.0 - w / 2).toDouble()).put("y", Math.round(quadro.getInt("height") / 2.0 - h / 2).toDouble())
        val total = doc.getJSONArray("layers").length()
        if (total >= 64) { mensagem = "O limite é de 64 camadas."; return }
        documentoNovo({ it.apply { getJSONArray("layers").put(c) } }, total)
    }

    internal val retoques: RetoquesDaImagem by lazy { RetoquesDaImagem.carregar(getApplication()) }

    /** Põe as camadas do retoque logo acima da foto escolhida (a última fica selecionada). */
    internal fun retocar(fazer: (foto: JSONObject, canvas: JSONObject) -> List<JSONObject>) = tarefa("Preparando retoque…") {
        val doc = JSONObject(documento!!.toString())
        val lista = doc.getJSONArray("layers")
        val foto = lista.getJSONObject(indice)
        val novas = fazer(foto, doc.getJSONObject("canvas"))
        require(lista.length() + novas.size <= 64) { "O limite é de 64 camadas." }
        val itens = (0 until lista.length()).map { lista.get(it) }.toMutableList()
        itens.addAll(indice + 1, novas)
        doc.put("layers", JSONArray(itens))
        atualizar(doc, fontes, indice + novas.size)
        mensagem = "Pinte na prévia onde quer o efeito."
    }

    /** Troca a foto pelo recorte com fundo transparente (ML Kit); a original fica oculta logo abaixo. */
    fun removerFundo() = tarefa("Separando o fundo…") {
        val doc = JSONObject(documento!!.toString())
        val lista = doc.getJSONArray("layers")
        require(lista.length() < 64) { "O limite é de 64 camadas." }
        val camada = lista.getJSONObject(indice)
        require(camada.getString("tipo") == "foto") { "Escolha uma camada de foto." }
        val foto = fontes.getValue(camada.getString("asset")).bitmap
        val mascara = br.com.smellsliketech.converter.figurinhas.Fundo.mascara(foto)
        val png = withContext(Dispatchers.Default) {
            val recorte = foto.copy(Bitmap.Config.ARGB_8888, true)
            try {
                android.graphics.Canvas(recorte).drawBitmap(mascara, 0f, 0f,
                    android.graphics.Paint().apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN) })
                java.io.ByteArrayOutputStream().also { recorte.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            } finally { recorte.recycle(); mascara.recycle() }
        }
        val fonte = withContext(Dispatchers.Default) { ProjetoImagem.fonte(png) }
        val original = JSONObject(camada.toString()).put("id", UUID.randomUUID().toString())
            .put("nome", (camada.getString("nome") + " (original)").take(512)).put("visivel", false)
        camada.put("asset", fonte.id)
        val itens = (0 until lista.length()).map { lista.get(it) }.toMutableList()
        itens.add(indice, original)
        doc.put("layers", JSONArray(itens))
        atualizar(doc, fontes + (fonte.id to fonte), indice + 1)
        mensagem = "Fundo removido. A foto original ficou oculta logo abaixo."
    }

    /** "Remover objeto": preenche na foto da camada a área pintada; a foto anterior fica no desfazer. */
    fun remover(pontos: List<DoubleArray>, raio: Double) = tarefa("Preenchendo a área marcada…") {
        val doc = documento ?: return@tarefa
        val (novo, fonte) = withContext(Dispatchers.Default) { RemoverObjeto.naFoto(doc, indice, fontes, listOf(RemoverObjeto.Pincelada(pontos, raio))) }
        val midias = fontes + (fonte.id to fonte)
        require(midias.values.sumOf { it.bitmap.width.toLong() * it.bitmap.height } <= 64L * 1024 * 1024) { "O histórico de fotos passou do limite de memória: salve o projeto e abra de novo." }
        atualizar(novo, midias, indice)
        mensagem = "Objeto removido. Desfazer volta à foto anterior."
    }

    fun texto(valor: String) = adicionar(DocumentoDeImagem.camadaNova("texto", "Texto").put("texto", valor))

    fun forma(tipo: String) = adicionar(DocumentoDeImagem.camadaNova("forma", DocumentoDeImagem.ROTULOS_DAS_FORMAS[DocumentoDeImagem.FORMAS.indexOf(tipo)]).apply {
        getJSONObject("forma").put("tipo", tipo).put("largura", 200.0).put("altura", if (tipo == "linha" || tipo == "seta") 0.0 else 120.0)
            .put("pontos", if (tipo == "poligono") DocumentoDeImagem.poligono(5) else JSONObject.NULL)
    })

    fun duplicar() = documentoNovo({ doc ->
        val lista = doc.getJSONArray("layers")
        require(lista.length() < 64) { "O limite é de 64 camadas." }
        val c = JSONObject(lista.getJSONObject(indice).toString())
        c.put("id", UUID.randomUUID().toString()).put("nome", (c.getString("nome") + " (cópia)").take(512))
            .put("x", c.getDouble("x") + 20).put("y", c.getDouble("y") + 20)
        val itens = (0 until lista.length()).map { lista.get(it) }.toMutableList()
        itens.add(indice + 1, c)
        doc.put("layers", JSONArray(itens))
    }, indice + 1)

    fun excluir() = documentoNovo({ doc ->
        val lista = doc.getJSONArray("layers")
        lista.remove(indice)
        doc
    }, indice - 1)

    fun mover(delta: Int) = tarefa {
        val doc = JSONObject(documento!!.toString())
        val lista = doc.getJSONArray("layers")
        val alvo = indice + delta
        if (alvo !in 0 until lista.length()) return@tarefa
        val atual = lista.get(indice)
        lista.put(indice, lista.get(alvo))
        lista.put(alvo, atual)
        atualizar(doc, fontes, alvo)
    }

    fun historico(desfazer: Boolean) = tarefa {
        val origem = if (desfazer) anteriores else posteriores
        val destino = if (desfazer) posteriores else anteriores
        val anterior = origem.lastOrNull() ?: return@tarefa
        val atual = documento!!.toString()
        mostrar(JSONObject(anterior), fontes, indice)
        destino.add(atual)
        origem.removeAt(origem.lastIndex)
    }

    fun salvar(uri: Uri, formato: String, ampliar: Boolean) = tarefa(if (formato == "sltimage") "Salvando projeto…" else "Exportando imagem…") {
        val doc = documento ?: return@tarefa
        withContext(Dispatchers.IO) {
            resolver.openOutputStream(uri, "wt")?.use { arquivo ->
                if (formato == "sltimage") ProjetoImagem.salvar(doc, fontes, arquivo)
                else {
                    // A prévia é reduzida: a exportação desenha o documento inteiro.
                    val img = withContext(Dispatchers.Default) { ProjetoImagem.render(doc, fontes) }
                    val saida = if (ampliar) AmpliadorSlti.ampliar(getApplication(), img) else img
                    try { Imagem.comprimir(saida, formato, if (formato == "jxl") 100 else 92, arquivo) }
                    finally { if (saida !== img) saida.recycle(); img.recycle() }
                }
            } ?: error("Não foi possível gravar o arquivo escolhido.")
        }
        mensagem = if (formato == "sltimage") "Projeto salvo." else "Imagem exportada."
    }

    override fun onCleared() {
        preview?.recycle()
        fontes.values.forEach { it.bitmap.recycle() }
    }
}
