package br.com.smellsliketech.converter.ui

import br.com.smellsliketech.converter.traduz
import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import br.com.smellsliketech.converter.conversao.Imagem
import br.com.smellsliketech.converter.imagem.AmpliadorSlti
import br.com.smellsliketech.converter.imagem.ComposicaoDaImagem
import br.com.smellsliketech.converter.imagem.DocumentoDeImagem
import br.com.smellsliketech.converter.imagem.FonteImagem
import br.com.smellsliketech.converter.imagem.ProjetoImagem
import br.com.smellsliketech.converter.imagem.RemoverObjeto
import br.com.smellsliketech.converter.imagem.RetoquesDaImagem
import br.com.smellsliketech.converter.imagem.TemaDaColagem
import br.com.smellsliketech.converter.imagem.conferirMemoriaDaImagem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import br.com.smellsliketech.converter.cloudsync.ServicoDeCloudSync

/** O maior lado da prévia na tela; a exportação desenha no tamanho do documento. */
private const val LADO_DA_PREVIA = 960

data class ProjetoImagemLocal(val id: String, val titulo: String)

class EditorImagemModelo(app: Application) : AndroidViewModel(app) {
    var documento by mutableStateOf<JSONObject?>(null)
        private set
    var preview by mutableStateOf<Bitmap?>(null)
        private set
    var projetosLocais by mutableStateOf<List<ProjetoImagemLocal>>(emptyList())
        private set
    private val bibliotecaDir = File(app.filesDir, "imagem")

    init {
        recarregarBiblioteca()
    }

    fun recarregarBiblioteca() {
        viewModelScope.launch(Dispatchers.IO) {
            val encontrados = if (bibliotecaDir.isDirectory) {
                bibliotecaDir.listFiles { f -> f.isDirectory }.orEmpty()
                    .mapNotNull { dir ->
                        val mf = File(dir, "manifest.json").takeIf { it.isFile } ?: return@mapNotNull null
                        runCatching {
                            val obj = JSONObject(mf.readText(Charsets.UTF_8))
                            val id = obj.optString("documentId").ifBlank { dir.name }
                            val titulo = obj.optString("title").ifBlank { "Projeto de imagem" }
                            mf.lastModified() to ProjetoImagemLocal(id, titulo)
                        }.getOrNull()
                    }
                    .sortedByDescending { it.first }
                    .map { it.second }
            } else emptyList()
            withContext(Dispatchers.Main) { projetosLocais = encontrados }
        }
    }

    /** Apaga a cópia deste aparelho (o SLT Cloud decide o resto: ver DialogoDeExcluirNoEstudio). */
    fun apagarDaBiblioteca(id: String) {
        if (id.isBlank() || id.contains("/") || id.contains("..")) return
        File(bibliotecaDir, id).takeIf { it.isDirectory }?.deleteRecursively()
        recarregarBiblioteca()
    }

    private fun salvarNaBiblioteca(doc: JSONObject, midias: Map<String, FonteImagem>) {
        val docId = doc.optString("documentId").takeIf { it.isNotBlank() && !it.contains("/") && !it.contains("..") } ?: return
        val copiaJson = doc.toString()
        val assetsUsados = mutableSetOf<String>()
        val camadas = doc.optJSONArray("layers") ?: JSONArray()
        for (i in 0 until camadas.length()) {
            val a = camadas.getJSONObject(i).optString("asset")
            if (a.matches(Regex("^[a-f0-9]{64}$"))) assetsUsados.add(a)
        }
        val snapshots = assetsUsados.mapNotNull { id -> midias[id]?.let { id to it.bytes } }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val pasta = File(bibliotecaDir, docId).apply { mkdirs() }
                val assetsDir = File(pasta, "assets").apply { mkdirs() }
                for ((id, bytes) in snapshots) {
                    val dst = File(assetsDir, id)
                    if (!dst.isFile) {
                        val tmp = File(assetsDir, "$id.${UUID.randomUUID()}.tmp")
                        tmp.writeBytes(bytes)
                        if (!tmp.renameTo(dst)) { dst.writeBytes(bytes); tmp.delete() }
                    }
                }
                val mf = File(pasta, "manifest.json")
                val tmpMf = File(pasta, "manifest.json.${UUID.randomUUID()}.tmp")
                tmpMf.writeText(copiaJson, Charsets.UTF_8)
                if (!tmpMf.renameTo(mf)) { mf.writeText(copiaJson, Charsets.UTF_8); tmpMf.delete() }
            }.onSuccess { ServicoDeCloudSync.aoSalvarProjeto(getApplication()) }
            recarregarBiblioteca()
        }
    }

    fun abrirDaBiblioteca(documentId: String) = tarefa("Abrindo projeto salvo…") {
        val pasta = File(bibliotecaDir, documentId)
        val mf = File(pasta, "manifest.json")
        require(mf.isFile) { "Projeto de imagem não encontrado localmente. Sincronize primeiro no SLT Cloud." }
        val (doc, midias) = withContext(Dispatchers.IO) {
            val parsed = DocumentoDeImagem.migrar(JSONObject(mf.readText(Charsets.UTF_8)))
            ProjetoImagem.conferir(parsed)
            val assetsDir = File(pasta, "assets")
            val loaded = mutableMapOf<String, FonteImagem>()
            val camadas = parsed.getJSONArray("layers")
            for (i in 0 until camadas.length()) {
                val c = camadas.getJSONObject(i)
                if (c.getString("tipo") != "foto") continue
                val id = c.getString("asset")
                if (id in loaded) continue
                val af = File(assetsDir, id)
                require(af.isFile) { "Uma imagem deste projeto está ausente." }
                val f = ProjetoImagem.fonte(af.readBytes())
                require(f.id == id) { "Uma imagem do projeto está corrompida." }
                loaded[id] = f
            }
            parsed to loaded
        }
        mostrar(doc, midias, doc.getJSONArray("layers").length() - 1)
        marcarComoSalvo(doc)
        anteriores.clear()
        posteriores.clear()
    }
    var indice by mutableIntStateOf(0)
    var ocupado by mutableStateOf(false)
        private set
    var mensagem by mutableStateOf("")
        private set
    var operacao by mutableStateOf("")
        private set
    var alterado by mutableStateOf(false)
        private set
    private var estadoSalvo: String? = null
    private var fontes = mapOf<String, FonteImagem>()
    private val anteriores = mutableStateListOf<String>()
    private val posteriores = mutableStateListOf<String>()
    val podeDesfazer get() = anteriores.isNotEmpty()
    val podeRefazer get() = posteriores.isNotEmpty()
    private val resolver get() = getApplication<Application>().contentResolver

    private fun tarefa(descricao: String = "Atualizando prévia…", aoConcluir: (() -> Unit)? = null, acao: suspend () -> Unit) {
        if (ocupado) return
        ocupado = true
        operacao = descricao
        mensagem = ""
        viewModelScope.launch {
            val concluiu = try {
                acao()
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: OutOfMemoryError) {
                mensagem = "O aparelho ficou sem memória. As alterações foram mantidas. Para exportar, escolha uma resolução menor."
                false
            } catch (e: Exception) {
                mensagem = e.localizedMessage ?: "Não foi possível processar a imagem."
                false
            } finally {
                ocupado = false
            }
            if (concluiu) aoConcluir?.invoke()
        }
    }

    private fun nomeDaImagem(uri: Uri): String = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: "Imagem"

    private suspend fun mostrar(doc: JSONObject, midias: Map<String, FonteImagem>, selecionar: Int) {
        val pixels = withContext(Dispatchers.Default) { ProjetoImagem.render(doc, midias, LADO_DA_PREVIA) }
        fontes = midias
        documento = doc
        alterado = doc.toString() != estadoSalvo
        // A prévia antiga não é reciclada aqui: o Compose ainda pode desenhá-la neste quadro.
        preview = pixels
        indice = selecionar.coerceIn(0, (doc.getJSONArray("layers").length() - 1).coerceAtLeast(0))
        salvarNaBiblioteca(doc, midias)
    }

    fun abrir(uri: Uri) = tarefa("Abrindo imagem…") {
        val nome = withContext(Dispatchers.IO) { nomeDaImagem(uri) }
        if (nome.endsWith(".sltimage", ignoreCase = true)) {
            val (doc, bytes) = withContext(Dispatchers.IO) {
                resolver.openInputStream(uri)?.use { ProjetoImagem.abrir(it) } ?: error("Não foi possível abrir o projeto.")
            }
            mostrar(doc, bytes, doc.getJSONArray("layers").length() - 1)
            marcarComoSalvo(doc)
            anteriores.clear()
            posteriores.clear()
        } else {
            val f = withContext(Dispatchers.IO) {
                resolver.openInputStream(uri)?.use { ProjetoImagem.fonte(ProjetoImagem.ler(it, 64 * 1024 * 1024)) }
                    ?: error("Não foi possível abrir a foto.")
            }
            val midias = fontes + (f.id to f)
            require(midias.values.sumOf { it.bytes.size.toLong() } <= 127L * 1024 * 1024) { "O arquivo do projeto ficou muito grande." }
            val doc = documento?.let { JSONObject(it.toString()) } ?: ProjetoImagem.novo(nome.substringBeforeLast('.'), f)
            val lista = doc.getJSONArray("layers")
            require(lista.length() < 64) { "O limite é de 64 camadas." }
            lista.put(ProjetoImagem.camada("foto", nome).put("asset", f.id))
            atualizar(doc, midias, lista.length() - 1)
        }
    }

    internal fun criarColagem(tema: TemaDaColagem, uris: List<Uri>) = tarefa("Montando colagem…") {
        require(uris.size == tema.espacos.size) { "Selecione ${tema.espacos.size} fotos para o tema ${tema.titulo}." }
        val fotos = withContext(Dispatchers.IO) {
            uris.map { uri ->
                val dados = resolver.openInputStream(uri)?.use { ProjetoImagem.ler(it, 64 * 1024 * 1024) }
                    ?: error("Não foi possível ler uma das fotos.")
                nomeDaImagem(uri) to withContext(Dispatchers.Default) { ProjetoImagem.fonteDeColagem(dados) }
            }
        }
        val doc = tema.documento(fotos)
        mostrar(doc, fotos.associate { it.second.id to it.second }, doc.getJSONArray("layers").length() - 1)
        estadoSalvo = null
        alterado = true
        anteriores.clear()
        posteriores.clear()
        mensagem = "Colagem criada. Selecione uma foto em Camadas para ajustá-la."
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

    fun girar() = documentoNovo({ ComposicaoDaImagem.cobrirComOFundo(DocumentoDeImagem.girar90(it), tamanhoDaFoto) })

    private val tamanhoDaFoto: (String) -> Pair<Int, Int>? = { id -> fontes[id]?.let { it.largura to it.altura } }

    private fun avisarPuladas(puladas: Int) {
        if (puladas > 0) mensagem = "Recortado. $puladas camada(s) já tinham máscara e ficaram com a delas."
    }

    /** Recorte na tela: retângulo, círculo (elipse no retângulo) ou contorno livre, em pixels do documento. */
    internal fun recortarNaTela(forma: String, area: ComposicaoDaImagem.Area, contorno: List<DoubleArray>) = tarefa("Recortando…") {
        val doc = JSONObject(documento!!.toString())
        val (novo, puladas) = withContext(Dispatchers.Default) {
            when (forma) {
                "circulo" -> ComposicaoDaImagem.recortarElipse(doc, area, tamanhoDaFoto)
                "livre" -> ComposicaoDaImagem.recortarLivre(doc, contorno, tamanhoDaFoto)
                else -> ComposicaoDaImagem.recortarRetangulo(doc, area, tamanhoDaFoto) to 0
            }
        }
        atualizar(novo, fontes, indice)
        avisarPuladas(puladas)
    }

    /** Muda o tamanho da imagem; o conteúdo cabe inteiro no centro e o resto vira fundo. */
    fun tamanho(largura: Int, altura: Int) = documentoNovo({ ComposicaoDaImagem.enquadrar(it, largura, altura, tamanhoDaFoto) })

    /** Fundo feito da própria foto, com um efeito; fica embaixo de tudo. */
    internal fun fundoDaFoto(efeito: ComposicaoDaImagem.Efeito, intensidade: Double) {
        val doc = documento ?: return
        val tinha = ComposicaoDaImagem.fundoAtual(doc) != null
        documentoNovo({ ComposicaoDaImagem.fundoDaFoto(it, efeito, intensidade, tamanhoDaFoto) }, if (tinha) indice else indice + 1)
    }

    /** Fundo transparente, de cor ou da foto: só um vale por vez. */
    fun fundoSem(cor: String?) {
        val doc = documento ?: return
        val tinha = ComposicaoDaImagem.fundoAtual(doc) != null
        documentoNovo({ ComposicaoDaImagem.semFundoDaFoto(it).apply { getJSONObject("canvas").put("fundo", cor ?: JSONObject.NULL) } },
            if (tinha) (indice - 1).coerceAtLeast(0) else indice)
    }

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
        val origem = fontes.getValue(camada.getString("asset"))
        conferirMemoriaDaImagem(origem.largura, origem.altura, 16)
        val foto = withContext(Dispatchers.Default) { origem.decodificar() }
        val png = try {
            val mascara = br.com.smellsliketech.converter.figurinhas.Fundo.mascara(foto)
            withContext(Dispatchers.Default) {
                val recorte = foto.copy(Bitmap.Config.ARGB_8888, true)
                try {
                    android.graphics.Canvas(recorte).drawBitmap(mascara, 0f, 0f,
                        android.graphics.Paint().apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN) })
                    java.io.ByteArrayOutputStream().also {
                        check(recorte.compress(Bitmap.CompressFormat.PNG, 100, it)) { "Não foi possível gravar a foto recortada." }
                    }.toByteArray()
                } finally { recorte.recycle(); mascara.recycle() }
            }
        } finally { foto.recycle() }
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
        require(midias.values.sumOf { it.bytes.size.toLong() } <= 127L * 1024 * 1024) { "O histórico de fotos ficou muito grande. Salve o projeto e abra de novo." }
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

    private fun marcarComoSalvo(doc: JSONObject) {
        estadoSalvo = doc.toString()
        alterado = false
    }

    fun fechar() {
        documento = null
        preview = null
        indice = 0
        mensagem = ""
        estadoSalvo = null
        alterado = false
        fontes = emptyMap()
        anteriores.clear()
        posteriores.clear()
    }

    var ultimaExportacaoUri by mutableStateOf<Uri?>(null)
        private set

    fun salvarProjeto(uri: Uri, aoSalvar: (() -> Unit)? = null) = tarefa("Salvando projeto…", aoSalvar) {
        val doc = documento ?: error("Abra um projeto antes de salvar.")
        withContext(Dispatchers.IO) {
            resolver.openOutputStream(uri, "wt")?.use { arquivo -> ProjetoImagem.salvar(doc, fontes, arquivo) }
                ?: error("Não foi possível gravar o arquivo escolhido.")
        }
        marcarComoSalvo(doc)
        mensagem = "Projeto salvo."
    }

    // ACTION_CREATE_DOCUMENT já cria um arquivo vazio. Só abrir o seletor com a imagem pronta.
    fun prepararExportacao(formato: String, ampliar: Boolean, maxLado: Int, pronta: (String) -> Unit) {
        val nome = "imagem-${UUID.randomUUID()}.tmp"
        val temporaria = File(getApplication<Application>().cacheDir, nome)
        tarefa("Preparando imagem…", { pronta(nome) }) {
            ultimaExportacaoUri = null
            val doc = documento ?: error("Abra um projeto antes de exportar.")
            // O limite do ampliador vale antes de desenhar: senão o aviso só vinha depois de toda a renderização.
            if (ampliar) {
                val (w, h) = ProjetoImagem.tamanhoDaExportacao(doc, maxLado)
                require(AmpliadorSlti.cabe(w, h)) {
                    traduz("Para ampliar 2×, a imagem pode ter até 4 megapixels antes da ampliação (esta tem {0} × {1} px). Escolha “Até 2.048 px” em Resolução de exportação.", w, h)
                }
            }
            var completa = false
            try {
                operacao = "Desenhando as camadas…"
                val img = withContext(Dispatchers.Default) { ProjetoImagem.render(doc, fontes, maxLado, previa = false) }
                try {
                    if (ampliar) operacao = "Ampliando 2×…"
                    val saida = if (ampliar) AmpliadorSlti.ampliar(getApplication(), img) else img
                    try {
                        operacao = if (formato == "jxl") "Gravando o JPEG XL…" else "Gravando a imagem…"
                        withContext(Dispatchers.IO) {
                            temporaria.outputStream().buffered().use {
                                Imagem.comprimir(saida, formato, if (formato == "jxl") 100 else 92, it)
                            }
                            check(temporaria.length() > 0) { "A imagem gerada está vazia." }
                        }
                    } finally { if (saida !== img) saida.recycle() }
                } finally { img.recycle() }
                completa = true
            } finally {
                if (!completa) temporaria.delete()
            }
        }
    }

    fun concluirExportacao(uri: Uri?, nome: String) {
        require(nome.matches(Regex("""imagem-[0-9a-f-]{36}\.tmp""")))
        val temporaria = File(getApplication<Application>().cacheDir, nome)
        if (uri == null) {
            temporaria.delete()
            return
        }
        tarefa("Gravando imagem…") {
            withContext(Dispatchers.IO) {
                try {
                    val bytes = temporaria.length()
                    check(bytes > 0) { "A prévia de exportação expirou. Exporte novamente." }
                    val copiados = resolver.openOutputStream(uri, "w")?.use { destino ->
                        temporaria.inputStream().use { it.copyTo(destino) }
                    }
                    check(copiados == bytes) { "Não foi possível gravar a imagem completa." }
                    // Nem todo provedor de documentos informa o tamanho (pipes e nuvem).
                    val tamanho = runCatching { resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull()
                    check(tamanho == null || tamanho < 0 || tamanho == bytes) {
                        "O destino não gravou a imagem completa. Exporte em outra pasta."
                    }
                } finally { temporaria.delete() }
            }
            ultimaExportacaoUri = uri
            mensagem = "Imagem exportada."
        }
    }
}
