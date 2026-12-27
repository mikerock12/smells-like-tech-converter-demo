package br.com.smellsliketech.converter.figurinhas

import br.com.smellsliketech.converter.traduz
import br.com.smellsliketech.converter.conversao.Repeticoes
import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import br.com.smellsliketech.converter.conversao.Andamento
import br.com.smellsliketech.converter.conversao.Entrada
import br.com.smellsliketech.converter.conversao.ErroDeConversao
import br.com.smellsliketech.converter.conversao.FilaDeConversoes
import br.com.smellsliketech.converter.conversao.Midia
import br.com.smellsliketech.converter.conversao.ModeloWhisper
import br.com.smellsliketech.converter.conversao.Opcoes
import br.com.smellsliketech.converter.conversao.Tipo
import br.com.smellsliketech.converter.conversao.ffmpeg.Ffmpeg
import br.com.smellsliketech.converter.dublagem.Dublagem
import br.com.smellsliketech.converter.dublagem.DublagensDosEstudios
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import java.io.File
import kotlin.math.roundToInt

/** De onde vem a figurinha: uma imagem parada, um GIF ou um vídeo. */
enum class TipoDaOrigem { IMAGEM, GIF, VIDEO }

/** O arquivo aberto no editor. `copia` é o arquivo no cache que o FFmpeg lê (vídeo e GIF). */
class Origem(val uri: Uri, val nome: String, val tipo: TipoDaOrigem, val copia: File?)

/**
 * O gerador de figurinhas: os pacotes guardados no app, o arquivo aberto no editor, a edição
 * e o trabalho de gerar a figurinha. Fica fora da tela para nada se perder ao girar o celular.
 */
/** Distância do texto até a borda nos atalhos "Em cima" e "Embaixo", em frações do lado. */
private const val MARGEM_DO_TEXTO = 0.06f
/** A letra da legenda: duas linhas cabem na largura da figurinha. */
private const val TAMANHO_DA_LEGENDA = 46f

class FigurinhasViewModel(aplicacao: Application) : AndroidViewModel(aplicacao) {
    private val contexto = aplicacao
    val pacotes = Pacotes(aplicacao)
    private val renderizador = Renderizador(aplicacao)
    // O mesmo renderizador: o cache das texturas de texto vale para a prévia e para as guias.
    private val compositor = CompositorDeFigurinhas(aplicacao, renderizador)

    var lista by mutableStateOf(pacotes.listar())
        private set
    var pacoteAberto by mutableStateOf<PacoteDeFigurinhas?>(null)
    var aviso by mutableStateOf<String?>(null)

    // ---- Editor ----
    var origem by mutableStateOf<Origem?>(null)
        private set
    /** Animada (trecho) ou estática (um quadro); imagem parada é sempre estática. */
    var animada by mutableStateOf(false)

    private val preferencias = aplicacao.getSharedPreferences("figurinhas", android.content.Context.MODE_PRIVATE)

    /** Quadros por segundo da animada (8, 10, 12 ou 15), iguais em toda figurinha; a escolha fica guardada. */
    var quadrosPorSegundo by mutableStateOf(
        preferencias.getInt("quadrosPorSegundo", Regras.QUADROS_POR_SEGUNDO_PADRAO).takeIf { it in Regras.QUADROS_POR_SEGUNDO }
            ?: Regras.QUADROS_POR_SEGUNDO_PADRAO,
    )
        private set

    fun mudarQuadrosPorSegundo(valor: Int) {
        if (valor !in Regras.QUADROS_POR_SEGUNDO) return
        if (valor == quadrosPorSegundo) return
        if (origem != null) registrar()
        quadrosPorSegundo = valor
        preferencias.edit().putInt("quadrosPorSegundo", valor).apply()
    }
    /** Quantas vezes a figurinha animada toca; 0 é sem fim. O WhatsApp pode repetir do jeito dele. */
    var repeticoes by mutableStateOf(0)
        private set


    // ---- Som da figurinha ----

    private val editorDeSom = SomDoEditor(aplicacao)
    var som by mutableStateOf<SomDaFigurinha?>(null)
    var brutoDoSom by mutableStateOf<SomDoEditor.Bruto?>(null)
    var gravandoSom by mutableStateOf(false)
    var trabalhandoNoSom by mutableStateOf<String?>(null)

    private fun novoSom(bruto: SomDoEditor.Bruto, origem: SomDaFigurinha.Origem, credito: String? = null) {
        editorDeSom.pararTocador()
        descartarBrutoDoSom()
        esquecerSomOriginal()
        brutoDoSom = bruto
        som = SomDaFigurinha(origem, bruto.arquivo.name, 0.0, minOf(SomDaFigurinha.DURACAO_MAX, bruto.segundos), credito = credito)
            .normalizado(bruto.segundos)
    }

    private var trabalhoDoSom: Job? = null

    private fun comSom(rotulo: String, acao: suspend () -> Unit) {
        if (trabalhandoNoSom != null || gravandoSom || ocupado != null) return
        trabalhoDoSom = viewModelScope.launch {
            trabalhandoNoSom = rotulo
            try { acao() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { aviso = e.message ?: "Não deu para preparar o som." }
            finally { if (coroutineContext[Job]?.isActive == true) trabalhandoNoSom = null }
        }
    }

    /** O bruto do som só é apagado quando é uma cópia do som; o vídeo de uma camada fica. */
    private fun descartarBrutoDoSom() {
        val arquivo = brutoDoSom?.arquivo ?: return
        val videos = (listOf(origem) + camadas.map { it.origem }).mapNotNull { it?.copia }
        if (arquivo.name.startsWith("som-") && arquivo !in videos) arquivo.delete()
    }

    /** Há uma camada de vídeo para dar o som à figurinha. */
    val temVideoParaOSom get() = videoParaOSom() != null

    /** A camada de vídeo que dá o som: a selecionada, se for vídeo; senão a principal ou o primeiro vídeo. */
    private fun videoParaOSom(): String? {
        val selecionadaVideo = camadaSelecionada?.takeIf { id -> camadas.any { it.id == id && it.visivel && it.origem?.tipo == TipoDaOrigem.VIDEO } }
        return selecionadaVideo
            ?: "principal".takeIf { origem?.tipo == TipoDaOrigem.VIDEO }
            ?: camadas.firstOrNull { it.visivel && it.origem?.tipo == TipoDaOrigem.VIDEO }?.id
    }

    /** Arquivo, início e fim do trecho da camada de vídeo do som. */
    private fun trechoDaCamadaDoSom(id: String?): Triple<File, Double, Double>? {
        if (id == "principal") {
            val arquivo = origem?.takeIf { it.tipo == TipoDaOrigem.VIDEO }?.copia ?: return null
            return Triple(arquivo, inicio, fim)
        }
        val camada = camadas.firstOrNull { it.id == id } ?: return null
        val arquivo = camada.origem?.takeIf { it.tipo == TipoDaOrigem.VIDEO }?.copia ?: return null
        return Triple(arquivo, camada.inicio, camada.fim ?: (camada.inicio + duracaoDaComposicao))
    }

    /** O nome da camada que dá o som, para mostrar na aba Som. */
    fun nomeDaCamadaDoSom(): String? {
        val id = som?.camada ?: return null
        return if (id == "principal") origem?.nome else camadas.firstOrNull { it.id == id }?.nome
    }

    /** Um ciclo da animação, em segundos: é o tamanho do laço do som do vídeo. */
    private fun cicloDaAnimacao(real: Double? = null) = (real ?: duracaoDaComposicao).coerceIn(0.1, SomDaFigurinha.DURACAO_MAX)

    /**
     * O que vai ser tocado: o bruto e o trecho. Com o áudio do vídeo, o trecho é recalculado a
     * cada vez a partir do corte atual da camada (mudar o corte muda o som junto). Com o projeto
     * reaberto, o bruto é o áudio guardado do trecho, que começa no mesmo ponto do vídeo.
     */
    private fun somParaTocar(real: Double? = null): Triple<File, SomDaFigurinha, Double?>? {
        val atual = som ?: return null
        if (!atual.doVideo) return Triple(brutoDoSom?.arquivo ?: return null, atual, null)
        val ciclo = cicloDaAnimacao(real)
        val (video, ini, fimDaCamada) = trechoDaCamadaDoSom(atual.camada) ?: return null
        val bruto = brutoDoSom?.arquivo?.takeIf { it.isFile } ?: video
        // O arquivo dublado não é o vídeo inteiro: começa em `desde`.
        return Triple(bruto, EdicaoDoSom.trechoDoVideo(atual, ini - atual.desde, fimDaCamada - atual.desde, ciclo), ciclo)
    }

    /** "Usar o áudio do vídeo": o som da figurinha passa a ser o da cena, nas minutagens do corte. */
    fun usarAudioDoVideo() = comSom("Lendo o áudio do vídeo…") {
        val id = videoParaOSom() ?: throw ErroDeConversao("Ponha um vídeo na figurinha para usar o áudio dele.")
        val (video, _, _) = trechoDaCamadaDoSom(id) ?: throw ErroDeConversao("Não deu para ler o vídeo desta camada.")
        if (!withContext(Dispatchers.IO) { editorDeSom.temAudio(video) }) throw ErroDeConversao("Este vídeo não tem áudio.")
        editorDeSom.pararTocador()
        descartarBrutoDoSom()
        esquecerSomOriginal()
        val anterior = som?.takeIf { it.doVideo || it.efeitos != EfeitosDoSom() }?.efeitos ?: EfeitosDoSom()
        brutoDoSom = SomDoEditor.Bruto(video, withContext(Dispatchers.IO) { editorDeSom.duracao(video) })
        som = SomDaFigurinha(SomDaFigurinha.Origem.VIDEO, "", efeitos = anterior, camada = id)
    }

    fun somDaGaleria(uri: Uri) = comSom("Abrindo o áudio…") { novoSom(editorDeSom.daGaleria(uri), SomDaFigurinha.Origem.GALERIA) }

    fun somAleatorio() = comSom("Sorteando um som livre…") {
        val (bruto, credito) = editorDeSom.aleatorio()
        novoSom(bruto, SomDaFigurinha.Origem.CATALOGO_LIVRE, credito)
    }

    fun alternarGravacaoDoSom() {
        if (editorDeSom.gravando) {
            gravandoSom = false
            editorDeSom.pararGravacao()?.let { novoSom(it, SomDaFigurinha.Origem.GRAVACAO) } ?: run { aviso = "A gravação não saiu. Tente de novo." }
        } else {
            runCatching { editorDeSom.comecarGravacao(); gravandoSom = true }.onFailure { aviso = "Não deu para usar o microfone: ${it.message}" }
        }
    }

    fun mudarSom(mudanca: (SomDaFigurinha) -> SomDaFigurinha) {
        val atual = som ?: return
        val novo = mudanca(atual)
        // Com o áudio do vídeo, o trecho segue a camada; só os efeitos mudam aqui.
        som = if (atual.doVideo) novo.copy(efeitos = novo.efeitos.normalizado(), inicio = atual.inicio, duracao = atual.duracao)
        else novo.normalizado(brutoDoSom?.segundos ?: atual.duracao)
        // O som ficou mais rápido ou mais lento: a legenda dele acompanha.
        val ritmo = som!!.efeitos.velocidade / atual.efeitos.velocidade
        if (ritmo != 1.0) camadas = camadas.map { if (it.falas.isNotEmpty() && it.fonteDasFalas == atual.camada) it.copy(falas = LegendaDaFigurinha.acelerar(it.falas, ritmo)) else it }
    }

    fun ouvirSom() {
        val (bruto, trecho, laco) = somParaTocar() ?: return
        comSom("Aplicando os efeitos…") { editorDeSom.ouvir(bruto, trecho, laco) }
    }

    fun removerSom() {
        trabalhoDoSom?.cancel()
        trabalhoDoSom = null
        trabalhandoNoSom = null
        editorDeSom.pararTudo()
        gravandoSom = false
        descartarBrutoDoSom()
        esquecerSomOriginal()
        som = null
        brutoDoSom = null
    }

    // ---- Legendas automáticas e dublagem ----

    /** A aba aberta no editor: fica aqui para voltar à mesma depois de baixar um modelo. */
    var abaDoEditor by mutableStateOf("ENQUADRAR")
    /** Muda a cada arquivo aberto: uma dublagem pedida em outra figurinha não entra nesta. */
    private var sessao = java.util.UUID.randomUUID().toString()
    private val pedidas = mutableMapOf<String, DublagemPedida>()
    /** O som de antes da dublagem, para voltar a ele. */
    private var somOriginal by mutableStateOf<Pair<SomDaFigurinha?, SomDoEditor.Bruto?>?>(null)
    val temSomOriginal get() = somOriginal != null

    private val dublagens = object : DublagensDosEstudios.Estudio {
        override suspend fun receber(chave: String, dublado: File, nome: String) = false
        override suspend fun receber(chave: String, pronta: Dublagem.Pronta, nome: String) = receberDublagem(chave, pronta)
        override fun avisar(mensagem: String) { aviso = mensagem }
    }

    init { DublagensDosEstudios.ligar("figurinhas", dublagens) }

    val dublando get() = DublagensDosEstudios.de("figurinhas")

    private fun esquecerSomOriginal() {
        somOriginal?.second?.arquivo?.let { arquivo ->
            val videos = (listOf(origem) + camadas.map { it.origem }).mapNotNull { it?.copia }
            if (arquivo.name.startsWith("som-") && arquivo != brutoDoSom?.arquivo && arquivo !in videos) arquivo.delete()
        }
        somOriginal = null
    }

    /** Há um vídeo ou um som para entender as falas. */
    val temFalaParaUsar get() = som != null || temVideoParaOSom

    /**
     * O arquivo e o trecho de onde saem as falas: o som da figurinha ou, sem som, o áudio do vídeo.
     * Os efeitos ficam de fora (voz de esquilo não se entende); só a velocidade muda os tempos.
     */
    private suspend fun fonteDasFalas(atual: SomDaFigurinha?, bruto: SomDoEditor.Bruto?): Pair<File, SomDaFigurinha> {
        if (atual != null && !atual.doVideo) {
            val arquivo = bruto?.arquivo?.takeIf { it.isFile } ?: throw ErroDeConversao("Escolha o som de novo.")
            return arquivo to atual
        }
        val id = atual?.camada ?: videoParaOSom() ?: throw ErroDeConversao("Ponha um vídeo ou um som com fala na figurinha primeiro.")
        val (video, ini, ate) = trechoDaCamadaDoSom(id) ?: throw ErroDeConversao("Não deu para ler o vídeo desta camada.")
        val arquivo = if (atual == null) video else bruto?.arquivo?.takeIf { it.isFile } ?: video
        if (!withContext(Dispatchers.IO) { editorDeSom.temAudio(arquivo) }) throw ErroDeConversao("Este vídeo não tem áudio.")
        val desde = atual?.desde ?: 0.0
        val base = atual ?: SomDaFigurinha(SomDaFigurinha.Origem.VIDEO, "", camada = id)
        return arquivo to EdicaoDoSom.trechoDoVideo(base, ini - desde, ate - desde, Regras.ANIMADA_MAX_SEGUNDOS)
    }

    private suspend fun audioDasFalas(atual: SomDaFigurinha?, bruto: SomDoEditor.Bruto?): Pair<File, SomDaFigurinha> {
        val (arquivo, trecho) = fonteDasFalas(atual, bruto)
        val audio = File.createTempFile("falas-", ".m4a", contexto.cacheDir)
        try {
            Ffmpeg.executar(contexto, EdicaoDoSom.comandoDoAudioDoTrecho(arquivo.absolutePath, audio.absolutePath, trecho.inicio, trecho.duracao), trecho.duracao)
            if (audio.length() == 0L) throw ErroDeConversao("Não deu para ler o áudio desta figurinha.")
        } catch (erro: Throwable) { audio.delete(); throw erro }
        return audio to trecho
    }

    /** Para a estimativa de tempo da dublagem: o arquivo e quantos segundos dele vão ser dublados. */
    val arquivoParaDublar: Uri? get() = (som?.takeIf { !it.doVideo }?.let { brutoDoSom?.arquivo } ?: trechoDaCamadaDoSom(som?.camada ?: videoParaOSom())?.first)?.let(Uri::fromFile)
    val segundosParaDublar: Double get() = som?.takeIf { !it.doVideo }?.duracao
        ?: trechoDaCamadaDoSom(som?.camada ?: videoParaOSom())?.let { (it.third - it.second).coerceIn(0.1, Regras.ANIMADA_MAX_SEGUNDOS) } ?: 0.0

    val temLegendas get() = camadas.any { it.visivel && it.falas.isNotEmpty() }
    val camadaDaLegenda get() = camadas.firstOrNull { it.falas.isNotEmpty() }

    /** Transcreve no aparelho o som que a figurinha vai tocar e põe as falas numa camada de legenda. */
    fun gerarLegendas(modelo: ModeloWhisper, idioma: String) {
        if (origem == null || ocupado != null || trabalhandoNoSom != null || gravandoSom) return
        if (!podeUsarEfeitos) { aviso = "Legendas precisam de figurinha animada, e esta está num pacote de estáticas. Crie uma figurinha nova para usar legendas."; return }
        pararEfeito()
        trabalho?.cancel()
        val fila = FilaDeConversoes.obter(contexto)
        trabalho = viewModelScope.launch {
            ocupado = "Gerando legendas automáticas…"
            progresso = 0
            restante = null
            // O serviço segura a CPU se a tela apagar no meio.
            val externo = fila.acompanhar("Legendas da figurinha") { cancelar() }
            var falha: String? = null
            var audio: File? = null
            try {
                val (arquivo, trecho) = audioDasFalas(som, brutoDoSom)
                audio = arquivo
                val transcricao = Midia.transcrever(contexto, Entrada(Uri.fromFile(arquivo), "figurinha.m4a", Tipo.AUDIO, arquivo.length()),
                    Opcoes(formato = "srt", modelo = modelo.id, idioma = idioma), aoAvancar = { progresso = it }, aoEstimar = {
                        restante = it
                        fila.atualizarExterno(externo, "Transcrevendo", progresso ?: 0, it, estimar = false)
                    })
                val falas = transcricao.trechos.map { FalaDaFigurinha(it.inicioMs / 1000.0, it.fimMs / 1000.0, it.texto) }
                if (!porLegenda(falas, trecho)) throw ErroDeConversao("Nenhuma fala foi reconhecida nesta figurinha.")
            } catch (erro: CancellationException) {
                falha = "Cancelada."
                throw erro
            } catch (erro: Exception) {
                falha = erro.message ?: "Não deu para gerar as legendas."
                aviso = falha
            } finally {
                audio?.delete()
                fila.concluirExterno(externo, falha)
                ocupado = null
                progresso = null
                restante = null
            }
        }
    }

    /** As falas (nos tempos do trecho) viram a camada de legenda; refazer mantém o estilo e o lugar. */
    private fun porLegenda(brutas: List<FalaDaFigurinha>, trecho: SomDaFigurinha): Boolean {
        val anterior = camadaDaLegenda
        val limite = if (temVideo) duracaoDisponivel else Regras.ANIMADA_MAX_SEGUNDOS
        val falas = LegendaDaFigurinha.preparar(LegendaDaFigurinha.acelerar(brutas, trecho.efeitos.velocidade), limite)
        if (falas.isEmpty()) return false
        if (anterior == null && camadas.size >= 12) throw ErroDeConversao("Use até 12 camadas adicionais por figurinha.")
        registrar()
        val texto = LegendaDaFigurinha.maisLarga(falas)
        val nova = anterior?.copy(falas = falas, fonteDasFalas = trecho.camada, visivel = true, edicao = anterior.edicao.copy(texto = texto))
            ?: CamadaDeFigurinha(nome = "Legendas", imagem = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), texto = true,
                edicao = Edicao(texto = texto, tamanhoDoTexto = TAMANHO_DA_LEGENDA, posicaoDoTexto = PosicaoDoTexto.BAIXO),
                ordem = (camadas.maxOfOrNull { it.ordem } ?: 0) + 1, falas = falas, fonteDasFalas = trecho.camada)
        camadas = if (anterior == null) camadas + nova else camadas.map { if (it.id == anterior.id) nova else it }
        animada = true
        camadaSelecionada = nova.id
        if (anterior == null) posicionarTexto(PosicaoDoTexto.BAIXO, registrarPasso = false)
        atualizarPrevia()
        return true
    }

    fun mudarFala(indice: Int, texto: String) = mudarFalas("fala:$indice") { falas ->
        falas.mapIndexed { i, fala -> if (i == indice) fala.copy(texto = texto.take(LegendaDaFigurinha.MAX_LETRAS)) else fala }
    }

    fun excluirFala(indice: Int) = mudarFalas("") { falas -> falas.filterIndexed { i, _ -> i != indice } }

    private fun mudarFalas(chave: String, mudanca: (List<FalaDaFigurinha>) -> List<FalaDaFigurinha>) {
        val camada = camadaDaLegenda ?: return
        val falas = mudanca(camada.falas)
        if (falas == camada.falas) return
        if (falas.isEmpty()) { excluirCamada(camada.id); return }
        registrar(chave)
        camadas = camadas.map { if (it.id == camada.id) it.copy(falas = falas, edicao = it.edicao.copy(texto = LegendaDaFigurinha.maisLarga(falas))) else it }
        atualizarPrevia()
    }

    /** Mostra na prévia o momento da fala, com a legenda selecionada para ajustar. */
    fun mostrarFala(indice: Int) {
        val camada = camadaDaLegenda ?: return
        val fala = camada.falas.getOrNull(indice) ?: return
        selecionarCamada(camada.id)
        mostrarInstante(((fala.inicio + fala.fim) / 2).toFloat())
    }

    /**
     * Dubla o som da figurinha em segundo plano. Só o trecho usado vai para a dublagem, e dá para
     * continuar editando enquanto isso.
     */
    fun dublar(opcoes: String, comLegenda: Boolean) {
        if (origem == null || DublagensDosEstudios.atual != null || trabalhandoNoSom != null || gravandoSom) return
        if (comLegenda && !podeUsarEfeitos) { aviso = "Legendas precisam de figurinha animada, e esta está num pacote de estáticas. Crie uma figurinha nova para usar legendas."; return }
        pararEfeito()
        comSom("Preparando o áudio para dublar…") {
            // Dublar de novo parte do original, e não da dublagem anterior.
            val atual = som
            val guardado = somOriginal
            val (fonte, bruto) = when {
                atual?.dublado != true -> atual to brutoDoSom
                guardado != null -> guardado
                else -> atual to brutoDoSom
            }
            val (audio, trecho) = audioDasFalas(fonte, bruto)
            val chave = java.util.UUID.randomUUID().toString()
            val doVideo = trecho.doVideo
            pedidas[chave] = DublagemPedida(sessao, trecho.camada.takeIf { doVideo }, if (doVideo) trecho.inicio + trecho.desde else 0.0, comLegenda)
            limparAudiosDublados(audio)
            DublagensDosEstudios.iniciar(contexto, "figurinhas", chave, audio.absolutePath,
                "figurinha.m4a", opcoes, "m4a", "Dublagem pronta: ela já é o som da figurinha.")
        }
    }

    /** O trecho enviado à dublagem fica no cache só até a próxima: uma dublagem interrompida continua dele. */
    private fun limparAudiosDublados(atual: File) {
        contexto.cacheDir.listFiles { arquivo -> arquivo.name.startsWith("falas-") && arquivo != atual }?.forEach { it.delete() }
    }

    private suspend fun receberDublagem(chave: String, pronta: Dublagem.Pronta): Boolean {
        val pedida = pedidas.remove(chave) ?: return false
        if (pedida.sessao != sessao || origem == null || gravandoSom) return false
        val trecho = pedida.camada?.let { trechoDaCamadaDoSom(it) ?: return false }
        editorDeSom.pararTocador()
        val destino = withContext(Dispatchers.IO) {
            File(contexto.cacheDir, "som-dublado-${chave.take(8)}.m4a").also { if (!pronta.arquivo.renameTo(it)) { pronta.arquivo.copyTo(it, overwrite = true); pronta.arquivo.delete() } }
        }
        val anterior = som
        if (anterior?.dublado == true) descartarBrutoDoSom()
        else { esquecerSomOriginal(); somOriginal = anterior to brutoDoSom }
        val segundos = withContext(Dispatchers.IO) { editorDeSom.duracao(destino) }
        brutoDoSom = SomDoEditor.Bruto(destino, segundos)
        som = SomDaFigurinha(SomDaFigurinha.Origem.DUBLAGEM, destino.name, 0.0, minOf(SomDaFigurinha.DURACAO_MAX, segundos),
            efeitos = anterior?.efeitos ?: EfeitosDoSom(), credito = anterior?.credito, camada = pedida.camada, desde = pedida.desde).let { if (it.doVideo) it else it.normalizado(segundos) }
        if (pedida.comLegenda) {
            val atraso = trecho?.let { it.second - pedida.desde } ?: 0.0
            val falas = LegendaDaFigurinha.deslocar(pronta.falas.map { FalaDaFigurinha(it.inicio, it.fim, it.texto) }, atraso)
            runCatching { porLegenda(falas, som!!) }.onFailure { if (it is CancellationException) throw it; aviso = it.message }
        }
        return true
    }

    /** Desfaz a dublagem: volta o som de antes (ou nenhum). */
    fun voltarAoSomOriginal() {
        val (anterior, bruto) = somOriginal ?: return
        if (trabalhandoNoSom != null) return
        pararEfeito()
        editorDeSom.pararTocador()
        descartarBrutoDoSom()
        som = anterior
        brutoDoSom = bruto
        somOriginal = null
    }


    fun mudarRepeticoes(valor: Int) {
        if (valor !in Repeticoes.TODAS || valor == repeticoes) return
        registrar()
        repeticoes = valor
    }

    var inicio by mutableStateOf(0.0)
    var fim by mutableStateOf(0.0)
    private var edicaoPrincipal by mutableStateOf(Edicao())
    var camadas by mutableStateOf<List<CamadaDeFigurinha>>(emptyList())
        private set
    var camadaSelecionada by mutableStateOf<String?>(null)
        private set
    var corDeFundo by mutableStateOf(android.graphics.Color.TRANSPARENT)
        private set
    var corFinalDoFundo by mutableStateOf<Int?>(null)
        private set
    var tempoDaPrevia by mutableStateOf(0f)
        private set
    private var instanteEscolhido = false
    private var previaPorCamada = false
    private var cursoresDasCamadas by mutableStateOf<Map<String, Float>>(emptyMap())
    private var duracaoEscolhida by mutableStateOf<Double?>(null)

    /** O maior trecho de mídia que anima (o da principal e os vídeos visíveis), até 10 s. */
    private val maiorTrecho get() = maxOf((fim - inicio).coerceAtLeast(0.0),
        camadas.filter { it.visivel && it.origem?.tipo == TipoDaOrigem.VIDEO }
            .maxOfOrNull { it.fim?.minus(it.inicio) ?: 0.0 } ?: 0.0).coerceIn(0.2, 10.0)

    /**
     * Até onde a composição pode ir: com vídeo, o fim do maior trecho escolhido (depois dele só
     * sobraria quadro vazio); só com GIF ou imagem, os 10 s do WhatsApp, porque o GIF se repete.
     */
    val duracaoDisponivel get() = if (temVideo) maiorTrecho else Regras.ANIMADA_MAX_SEGUNDOS
    private val temVideo get() = origem?.tipo == TipoDaOrigem.VIDEO || camadas.any { it.visivel && it.origem?.tipo == TipoDaOrigem.VIDEO }

    /** A duração escolhida, sem nunca passar do tempo de mídia disponível; sem escolha, o maior trecho. */
    val duracaoDaComposicao get() = (duracaoEscolhida ?: duracaoAutomatica).coerceIn(0.2, duracaoDisponivel)

    /** Com vídeo ou GIF principal, o maior trecho; só com imagens, o tempo de um efeito se mostrar. */
    private val duracaoAutomatica get() = if (temVideo || origem?.tipo == TipoDaOrigem.GIF) maiorTrecho else
        // Só com imagem, a legenda precisa de tempo para passar inteira.
        maxOf(EfeitosDaFigurinha.DURACAO_SEM_MIDIA, camadas.filter { it.visivel }.maxOfOrNull { c -> c.falas.maxOfOrNull { it.fim } ?: 0.0 } ?: 0.0)
    val tempoDaCamadaSelecionada get() = cursoresDasCamadas[camadaSelecionada ?: "principal"] ?: 0f
    val posicaoDoPlayer get() = inicioSelecionado + tempoDaCamadaSelecionada.coerceIn(0f,
        (fimSelecionado - inicioSelecionado).toFloat().coerceAtLeast(0f))
    private var trabalhoDaPrevia: Job? = null
    private fun selecionada() = camadas.firstOrNull { it.id == camadaSelecionada }
    val origemSelecionada get() = if (camadaSelecionada == null) origem else selecionada()?.origem
    fun origemDaCamada(id: String?) = if (id == null) origem else camadas.firstOrNull { it.id == id }?.origem
    val inicioSelecionado get() = selecionada()?.inicio ?: inicio
    val fimSelecionado get() = if (camadaSelecionada == null) fim
        else selecionada()?.let { it.fim ?: (it.inicio + (fim - inicio).coerceIn(0.2, 10.0)) } ?: 0.0
    var edicao: Edicao
        get() = selecionada()?.edicao ?: edicaoPrincipal
        set(valor) {
            if (camadaSelecionada == null) edicaoPrincipal = valor
            else camadas = camadas.map { if (it.id == camadaSelecionada) it.copy(edicao = valor) else it }
        }
    var emojis by mutableStateOf(listOf(Pacotes.EMOJI_PADRAO))

    /** A figurinha do pacote reaberta no editor (pacote, arquivo): salvar pode trocar essa ou criar outra. */
    var editando by mutableStateOf<Pair<String, String>?>(null)
        private set

    /** As guias do enquadramento enquanto o dedo mexe (ou logo depois de um ajuste pelos controles). */
    var guias by mutableStateOf<List<Guias.Guia>>(emptyList())
        private set
    var mostrandoGuias by mutableStateOf(false)
        private set
    /** Girando, o giro encaixou no reto (0°, 90°, 180°). */
    var giroReto by mutableStateOf(false)
        private set
    private var trabalhoDasGuias: Job? = null

    /** A figurinha de verdade, gerada pelo botão de prévia: a mesma que o Salvar gravaria. */
    class PreviaFinal(
        val arquivo: File,
        val segundos: Double,
        val bytes: Int,
        val quadrosPorSegundo: Int,
        val animada: Boolean,
        val encurtada: Boolean,
        internal val assinatura: Any,
        /** O som pronto para o WhatsApp (o mesmo Opus que o Salvar grava), ou nulo sem som. */
        val som: File? = null,
        /** Com o áudio do vídeo, o som tem um ciclo exato e recomeça junto a cada repetição. */
        val somEmLaco: Boolean = false,
    )
    var previaFinal by mutableStateOf<PreviaFinal?>(null)
        private set
    var exibindoPreviaFinal by mutableStateOf(false)

    /** A imagem base do editor (a imagem, ou o quadro de vídeo escolhido) e a máscara do fundo. */
    private var basePrincipal by mutableStateOf<Bitmap?>(null)
    private var mascaraPrincipal by mutableStateOf<Bitmap?>(null)
    private var mascaraManualPrincipal = false
    var base: Bitmap?
        get() = selecionada()?.imagem ?: basePrincipal
        private set(valor) { basePrincipal = valor }
    var mascara: Bitmap?
        get() = selecionada()?.mascara ?: if (camadaSelecionada == null) mascaraPrincipal else null
        private set(valor) {
            if (camadaSelecionada == null) mascaraPrincipal = valor
            else camadas = camadas.map { if (it.id == camadaSelecionada) it.copy(mascara = valor) else it }
        }
    var previa by mutableStateOf<Bitmap?>(null)
        private set
    var ocupado by mutableStateOf<String?>(null)
        private set
    var progresso by mutableStateOf<Int?>(null)
        private set
    /** O tempo que falta (segundos), pelo mesmo cálculo das conversões; null enquanto não dá. */
    var restante by mutableStateOf<Int?>(null)
        private set
    private var andamento = Andamento()

    /**
     * Uma só porcentagem, de 0 a 100, somando as etapas pelo peso de cada uma; nunca volta
     * para trás. `etapa` é o que aparece no diálogo.
     */
    private fun relatar(fracao: Double, etapa: String) {
        val novo = (fracao * 100).toInt().coerceIn(0, 99)
        progresso = maxOf(progresso ?: 0, novo)
        ocupado = etapa
        restante = andamento.registrar(progresso!!)
    }
    private var trabalho: Job? = null
    private var trabalhoDaBase: Job? = null
    private val trabalhosDasCamadas = mutableMapOf<String, Job>()
    private var versaoDoEditor = 0

    private data class EstadoDoEditor(
        val base: Bitmap?, val edicao: Edicao, val mascara: Bitmap?, val manual: Boolean,
        val camadas: List<CamadaDeFigurinha>, val selecionada: String?, val fundo: Int, val fundoFinal: Int?,
        val emojis: List<String>, val inicio: Double, val fim: Double, val animada: Boolean, val fps: Int,
        val duracao: Double?, val repeticoes: Int,
    )
    private val historico = HistoricoDeEdicao<EstadoDoEditor>(peso = { estado ->
        (listOfNotNull(estado.base, estado.mascara) + estado.camadas.flatMap { listOfNotNull(it.imagem, it.mascara) }).distinct().sumOf { it.allocationByteCount.toLong() }
    })
    private val copiasRetidas = mutableSetOf<File>()
    var podeDesfazer by mutableStateOf(false)
        private set
    var podeRefazer by mutableStateOf(false)
        private set
    private fun estadoDoEditor() = EstadoDoEditor(basePrincipal, edicaoPrincipal, mascaraPrincipal, mascaraManualPrincipal,
        camadas, camadaSelecionada, corDeFundo, corFinalDoFundo, emojis, inicio, fim, animada, quadrosPorSegundo, duracaoEscolhida, repeticoes)
    private fun atualizarHistorico() { podeDesfazer = historico.podeDesfazer; podeRefazer = historico.podeRefazer }
    private fun registrar(chave: String = "") {
        historico.registrar(estadoDoEditor(), chave)
        atualizarHistorico()
    }
    fun iniciarAlteracao() = historico.iniciar()
    fun terminarAlteracao() = historico.terminar()
    fun desfazer() { historico.desfazer(estadoDoEditor())?.let(::restaurar) }
    fun refazer() { historico.refazer(estadoDoEditor())?.let(::restaurar) }
    private fun restaurar(estado: EstadoDoEditor) {
        trabalhoDaBase?.cancel(); versaoDoEditor++
        trabalhosDasCamadas.values.forEach { it.cancel() }; trabalhosDasCamadas.clear()
        basePrincipal = estado.base
        edicaoPrincipal = estado.edicao; mascaraPrincipal = estado.mascara; mascaraManualPrincipal = estado.manual
        camadas = estado.camadas; camadaSelecionada = estado.selecionada
        corDeFundo = estado.fundo; corFinalDoFundo = estado.fundoFinal; emojis = estado.emojis
        inicio = estado.inicio; fim = estado.fim; animada = estado.animada
        quadrosPorSegundo = estado.fps
        duracaoEscolhida = estado.duracao
        repeticoes = estado.repeticoes
        tempoDaPrevia = tempoDaPrevia.coerceIn(0f, duracaoDaComposicao.toFloat())
        preferencias.edit().putInt("quadrosPorSegundo", estado.fps).apply()
        if (!temEfeitos) pararEfeito()
        atualizarHistorico(); atualizarPrevia()
    }
    fun mudarAnimada(valor: Boolean) { if (animada != valor) { registrar(); animada = valor } }
    fun mudarEmojis(valor: List<String>) { if (emojis != valor) { registrar(); emojis = valor } }
    fun mudarDuracao(valor: Float) {
        if (!valor.isFinite()) return
        registrar("duracao")
        // Igual ao automático não vale como escolha: acompanha os próximos cortes.
        duracaoEscolhida = valor.toDouble().coerceIn(0.2, duracaoDisponivel).takeIf { kotlin.math.abs(it - duracaoAutomatica) > 0.001 }
        tempoDaPrevia = tempoDaPrevia.coerceAtMost(duracaoDaComposicao.toFloat())
        atualizarPrevia()
    }
    fun mudarTrecho(de: Double, ate: Double) {
        if (!de.isFinite() || !ate.isFinite() || de < 0 || ate <= de) return
        if (de == inicio && ate == fim) return
        registrar("trecho")
        duracaoEscolhida = null
        val inicioMudou = inicio != de
        camadas = camadas.map { if (it.origem?.tipo == TipoDaOrigem.VIDEO && it.fim == null)
            it.copy(fim = it.inicio + (fim - inicio).coerceIn(0.2, 10.0)) else it }
        if (inicioMudou) acompanharCorte("principal", de - inicio)
        inicio = de; fim = ate
        cursorDaCamada("principal", if (inicioMudou) 0f else (cursoresDasCamadas["principal"] ?: 0f).coerceAtMost((ate - de).toFloat()))
        tempoDaPrevia = tempoDaPrevia.coerceIn(0f, duracaoDaComposicao.toFloat())
        if (inicioMudou) carregarBase()
        else atualizarPrevia()
    }

    /** O corte do player pertence à camada selecionada; a duração da composição é separada. */
    fun mudarTrechoSelecionado(de: Double, ate: Double) = mudarTrechoDaCamada(camadaSelecionada, de, ate)

    fun mudarTrechoDaCamada(id: String?, de: Double, ate: Double) {
        if (id == null) { mudarTrecho(de, ate); return }
        val camada = camadas.firstOrNull { it.id == id } ?: return
        if (camada.origem?.tipo != TipoDaOrigem.VIDEO || !de.isFinite() || !ate.isFinite() || de < 0 || ate <= de) return
        val limite = minOf(ate, de + Regras.ANIMADA_MAX_SEGUNDOS)
        if (de == camada.inicio && limite == camada.fim) return
        registrar("trecho:${camada.id}")
        duracaoEscolhida = null
        camadas = camadas.map { if (it.id == camada.id) it.copy(inicio = de, fim = limite) else it }
        if (de != camada.inicio) acompanharCorte(camada.id, de - camada.inicio)
        cursorDaCamada(camada.id, if (de != camada.inicio) 0f else (cursoresDasCamadas[id] ?: 0f).coerceAtMost((limite - de).toFloat()))
        atualizarPrevia()
        if (de != camada.inicio) carregarBaseDaCamada(camada.id)
    }

    /** O começo do corte mudou: a legenda tirada desse vídeo continua junto da cena. */
    private fun acompanharCorte(id: String, segundos: Double) {
        val velocidade = som?.takeIf { it.camada == id }?.efeitos?.velocidade ?: 1.0
        camadas = camadas.map { if (it.falas.isNotEmpty() && it.fonteDasFalas == id) it.copy(falas = LegendaDaFigurinha.deslocar(it.falas, segundos / velocidade)) else it }
    }

    fun mostrarInstanteDaSelecionada(segundosNaOrigem: Double) = mostrarInstanteDaCamada(camadaSelecionada, segundosNaOrigem)

    fun mostrarInstanteDaCamada(id: String?, segundosNaOrigem: Double) {
        if (!segundosNaOrigem.isFinite()) return
        if (origemDaCamada(id) == null) return
        cancelarEfeito()
        val camada = camadas.firstOrNull { it.id == id }
        val de = camada?.inicio ?: inicio
        val ate = if (id == null) fim else camada?.fim ?: (de + (fim - inicio).coerceIn(0.2, 10.0))
        cursorDaCamada(id ?: "principal", (segundosNaOrigem - de).toFloat()
            .coerceIn(0f, (ate - de).toFloat().coerceAtLeast(0f)))
        atualizarPrevia()
    }

    private fun cursorDaCamada(id: String, segundos: Float) {
        cursoresDasCamadas = cursoresDasCamadas + (id to segundos)
        previaPorCamada = true
        instanteEscolhido = true
    }

    private suspend fun duracaoDoVideo(arquivo: File): Double = withContext(Dispatchers.IO) {
        val leitor = android.media.MediaMetadataRetriever()
        try {
            leitor.setDataSource(arquivo.absolutePath)
            val doArquivo = leitor.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toDoubleOrNull()
                ?.div(1000)?.takeIf { it.isFinite() && it > 0 } ?: Regras.ANIMADA_MAX_SEGUNDOS
            // A duração do arquivo é a da faixa mais longa, muitas vezes o áudio: vale a da imagem.
            Producao.segundosDaImagem(arquivo)?.takeIf { it < doArquivo } ?: doArquivo
        } finally { leitor.release() }
    }

    private fun carregarBaseDaCamada(id: String) {
        trabalhosDasCamadas[id]?.cancel()
        val camada = camadas.firstOrNull { it.id == id } ?: return
        val arquivo = camada.origem?.copia ?: return
        trabalhosDasCamadas[id] = viewModelScope.launch {
            delay(300)
            ocupado = "Preparando a imagem…"
            try {
                val imagem = Producao.quadro(contexto, arquivo, camada.inicio)
                ensureActive()
                val atual = camadas.firstOrNull { it.id == id }
                if (atual == null || atual.origem !== camada.origem || atual.inicio != camada.inicio) { imagem.recycle(); return@launch }
                camadas = camadas.map { if (it.id == id) it.copy(imagem = imagem, mascara = null, mascaraManual = false) else it }
                if (atual.edicao.removerFundo) calcularMascara(id)
                atualizarPrevia()
            } catch (erro: CancellationException) { throw erro }
            catch (erro: Exception) { aviso = erro.message ?: "Não deu para preparar a camada." }
            finally { ocupado = null }
        }
    }

    fun recarregar() {
        lista = pacotes.listar()
        pacoteAberto = pacoteAberto?.let { pacotes.ler(it.id) }
    }

    // ---- Abrir um arquivo ----

    fun abrir(uri: Uri) {
        trabalho?.cancel()
        trabalho = viewModelScope.launch {
            ocupado = "Abrindo o arquivo…"
            try {
                val resolvedor = contexto.contentResolver
                val nome = resolvedor.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                } ?: uri.lastPathSegment ?: "arquivo"
                val mime = tipoMime(uri, nome)
                val tipo = when {
                    mime == "image/gif" || nome.endsWith(".gif", true) -> TipoDaOrigem.GIF
                    mime.startsWith("video/") -> TipoDaOrigem.VIDEO
                    mime.startsWith("image/") -> TipoDaOrigem.IMAGEM
                    else -> throw ErroDeConversao("Escolha uma imagem, um GIF ou um vídeo.")
                }
                limparEditor()
                val copia = if (tipo == TipoDaOrigem.IMAGEM) null
                else Ffmpeg.copiar(contexto, Entrada(uri, nome, if (tipo == TipoDaOrigem.VIDEO) Tipo.VIDEO else Tipo.IMAGEM, 0))
                origem = Origem(uri, nome, tipo, copia)
                animada = tipo != TipoDaOrigem.IMAGEM
                inicio = 0.0
                fim = if (tipo == TipoDaOrigem.IMAGEM) 0.0 else if (tipo == TipoDaOrigem.VIDEO)
                    minOf(duracaoDoVideo(copia!!), Regras.ANIMADA_MAX_SEGUNDOS) else Regras.ANIMADA_MAX_SEGUNDOS
                carregarBase()
            } catch (erro: Exception) {
                aviso = erro.message ?: "Não deu para abrir o arquivo."
                origem = null
            } finally {
                ocupado = null
            }
        }
    }

    /** A imagem que o editor mostra: a imagem, ou o quadro do vídeo/GIF no início marcado. */
    fun carregarBase() {
        val atual = origem ?: return
        trabalhoDaBase?.cancel()
        trabalhoDaBase = viewModelScope.launch {
            // Arrastando o início do trecho: espera o dedo parar antes de tirar o quadro.
            if (basePrincipal != null) delay(300)
            ocupado = "Preparando a imagem…"
            try {
                val imagem = when (atual.tipo) {
                    TipoDaOrigem.IMAGEM -> withContext(Dispatchers.IO) { decodificar(atual.uri) }
                    else -> Producao.quadro(contexto, atual.copia!!, inicio)
                }
                ensureActive()
                if (origem !== atual) return@launch
                basePrincipal = imagem
                mascaraPrincipal = null
                mascaraManualPrincipal = false
                if (edicaoPrincipal.removerFundo) calcularMascara(null)
                atualizarPrevia()
            } catch (erro: CancellationException) {
                throw erro
            } catch (erro: Exception) {
                aviso = erro.message ?: "Não deu para preparar a imagem."
            } finally {
                ocupado = null
            }
        }
    }

    private fun decodificar(uri: Uri): Bitmap {
        val fonte = ImageDecoder.createSource(contexto.contentResolver, uri)
        return ImageDecoder.decodeBitmap(fonte) { decodificador, info, _ ->
            decodificador.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decodificador.isMutableRequired = false
            val maior = maxOf(info.size.width, info.size.height)
            if (maior > 1024) {
                val escala = 1024f / maior
                decodificador.setTargetSize((info.size.width * escala).roundToInt(), (info.size.height * escala).roundToInt())
            }
        }
    }

    // ---- Editar ----

    private val temMidiaAnimada get() = origem?.tipo?.let { it != TipoDaOrigem.IMAGEM } == true || camadas.any { it.origem?.tipo?.let { tipo -> tipo != TipoDaOrigem.IMAGEM } == true }
    val temEfeitos get() = EfeitosDaFigurinha.tem(edicaoPrincipal) || camadas.any { it.visivel && EfeitosDaFigurinha.tem(it.edicao) }

    /** Reeditando uma animada, ela continua animada: o pacote não aceita outro tipo. */
    val temAnimacao get() = temMidiaAnimada || temEfeitos || temLegendas || (editando != null && animada)

    /** O WhatsApp não mistura estáticas e animadas: uma estática reaberta não pode ganhar efeitos. */
    val podeUsarEfeitos get() = editando == null || animada

    /** O que vai para o pacote: animada de fato, e não só a escolha guardada. */
    private val saiAnimada get() = animada && temAnimacao

    fun selecionarCamada(id: String?) {
        camadaSelecionada = id
        // A composição pode estar depois do fim desta camada. Selecioná-la volta
        // à inspeção do próprio vídeo, sem alterar seu corte nem os outros cursores.
        if (origemSelecionada?.tipo == TipoDaOrigem.VIDEO) mostrarInstanteDaCamada(id, posicaoDoPlayer)
    }

    fun mudarFundo(cor: Int, final: Int? = null) {
        if (cor == corDeFundo && final == corFinalDoFundo) return
        registrar("fundo")
        corDeFundo = cor
        corFinalDoFundo = final
        atualizarPrevia()
    }

    fun moverCamada(id: String, passo: Int) {
        // Inclui a mídia principal (ordem zero) na ordenação.
        val ordem = (camadas.map { it.id to it.ordem } + ("" to 0)).sortedBy { it.second }.map { it.first }.toMutableList()
        val indice = ordem.indexOf(id)
        if (indice < 0) return
        registrar()
        val alvo = (indice + passo).coerceIn(0, ordem.lastIndex)
        ordem.add(alvo, ordem.removeAt(indice))
        val principal = ordem.indexOf("")
        camadas = camadas.map { it.copy(ordem = ordem.indexOf(it.id) - principal) }
        atualizarPrevia()
    }

    fun ocultarCamada(id: String) {
        registrar()
        camadas = camadas.map { if (it.id == id) it.copy(visivel = !it.visivel) else it }
        atualizarPrevia()
    }

    fun excluirCamada(id: String) {
        val removida = camadas.firstOrNull { it.id == id } ?: return
        registrar()
        trabalhosDasCamadas.remove(id)?.cancel()
        camadas = camadas.filterNot { it.id == id }
        removida.origem?.copia?.let { copiasRetidas += it }
        if (camadaSelecionada == id) camadaSelecionada = null
        if (!temAnimacao) animada = false
        atualizarPrevia()
    }

    fun adicionarTexto(texto: String = "Seu texto", emoji: Boolean = false, modelo: Edicao? = null) {
        if (camadas.size >= 12) { aviso = "Use até 12 camadas adicionais por figurinha."; return }
        registrar()
        // O texto é um objeto: começa no meio, no tamanho natural, e se move como uma imagem.
        val edicaoDoTexto = modelo ?: Edicao(texto = texto, tamanhoDoTexto = if (emoji) 180f else 64f, posicaoDoTexto = PosicaoDoTexto.MEIO,
            corDoContornoDoTexto = if (emoji) android.graphics.Color.TRANSPARENT else android.graphics.Color.BLACK)
        val camada = CamadaDeFigurinha(nome = if (emoji) "Emoji $texto" else "Texto",
            imagem = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), texto = true,
            edicao = edicaoDoTexto.copy(zoom = 1f, deslocamentoX = 0f, deslocamentoY = 0f, contorno = false, removerFundo = false, recorte = null),
            ordem = (camadas.maxOfOrNull { it.ordem } ?: 0) + 1)
        camadas = camadas + camada
        camadaSelecionada = camada.id
        atualizarPrevia()
    }

    /** A camada selecionada é um texto (as abas mostram os controles do texto como objeto). */
    val textoSelecionado: Boolean get() = camadas.firstOrNull { it.id == camadaSelecionada }?.texto == true

    /** O texto antigo, desenhado direto na mídia principal (figurinhas de antes desta versão). */
    val temTextoAntigo: Boolean get() = edicaoPrincipal.texto.isNotBlank()

    /**
     * O texto antigo vira uma camada de texto que se move como objeto, com a mesma fonte, cor
     * e tamanho, no mesmo lugar (em cima, no meio ou embaixo).
     */
    fun transformarTextoEmObjeto() {
        val antigo = edicaoPrincipal.takeIf { it.texto.isNotBlank() } ?: return
        adicionarTexto(modelo = Edicao(texto = antigo.texto, fonte = antigo.fonte, corDoTexto = antigo.corDoTexto,
            corDoContornoDoTexto = antigo.corDoContornoDoTexto, tamanhoDoTexto = antigo.tamanhoDoTexto, posicaoDoTexto = antigo.posicaoDoTexto))
        // No mesmo passo de desfazer da criação da camada.
        edicaoPrincipal = edicaoPrincipal.copy(texto = "")
        posicionarTexto(antigo.posicaoDoTexto, registrarPasso = false)
    }

    /**
     * Atalhos "Em cima", "No meio" e "Embaixo": centraliza na horizontal e encosta o texto a 6%
     * da borda (ou no centro). Depois a pessoa arrasta como quiser.
     */
    fun posicionarTexto(posicao: PosicaoDoTexto, registrarPasso: Boolean = true) {
        val camada = camadas.firstOrNull { it.id == camadaSelecionada && it.texto } ?: return
        val base = camada.edicao.copy(deslocamentoX = 0f, deslocamentoY = 0f, posicaoDoTexto = posicao)
        val (w, h) = medidas(camada, base)
        val caixa = Guias.caixa(w, h, edicaoNasGuias(camada, base))
        val meiaAltura = caixa?.let { (it.base - it.topo) / 2 } ?: 0.1f
        val y = when (posicao) {
            PosicaoDoTexto.CIMA -> -0.5f + MARGEM_DO_TEXTO + meiaAltura
            PosicaoDoTexto.MEIO -> 0f
            PosicaoDoTexto.BAIXO -> 0.5f - MARGEM_DO_TEXTO - meiaAltura
        }
        if (registrarPasso) ajustar(base.copy(deslocamentoY = y)) else { edicao = base.copy(deslocamentoY = y); atualizarPrevia() }
    }

    /** A mídia original da camada selecionada (para desenhar o recorte por cima); nulo no texto. */
    val imagemParaRecorte: Bitmap? get() = selecionadaNaComposicao()?.takeIf { !it.texto }?.imagem

    /** Recorta a mídia selecionada (nulo tira o recorte). O pedaço passa a caber no lugar da mídia inteira. */
    fun recortar(recorte: Recorte?) {
        if (textoSelecionado) return
        val valido = recorte?.takeIf { it.valido }
        if (recorte != null && valido == null) { aviso = "Recorte pequeno demais. Marque uma área maior."; return }
        if (valido == edicao.recorte) return
        registrar()
        edicao = edicao.copy(recorte = valido)
        atualizarPrevia()
    }

    /** O tipo pelo provedor; num `file://` (stickers do catálogo, testes), pela extensão. */
    private fun tipoMime(uri: Uri, nome: String): String =
        contexto.contentResolver.getType(uri)
            ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(nome.substringAfterLast('.', "").lowercase())
            ?: ""

    fun adicionarMidia(uri: Uri, comoFundo: Boolean = false, descartarAoAbrir: Boolean = false) {
        trabalho = viewModelScope.launch {
            ocupado = "Adicionando a camada…"
            var copia: File? = null
            try {
                require(camadas.size < 12) { "Use até 12 camadas adicionais por figurinha." }
                val resolvedor = contexto.contentResolver
                val nome = resolvedor.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: uri.lastPathSegment.orEmpty()
                val mime = tipoMime(uri, nome)
                val tipo = when {
                    mime == "image/gif" || nome.endsWith(".gif", true) -> TipoDaOrigem.GIF
                    mime.startsWith("video/") -> TipoDaOrigem.VIDEO
                    mime.startsWith("image/") || nome.endsWith(".png", true) || nome.endsWith(".webp", true) -> TipoDaOrigem.IMAGEM
                    else -> throw ErroDeConversao("Escolha uma imagem, um GIF ou um vídeo.")
                }
                copia = if (tipo == TipoDaOrigem.IMAGEM) null else Ffmpeg.copiar(contexto, Entrada(uri, nome, if (tipo == TipoDaOrigem.VIDEO) Tipo.VIDEO else Tipo.IMAGEM, 0))
                val imagem = if (copia == null) withContext(Dispatchers.IO) { decodificar(uri) } else Producao.quadro(contexto, copia, 0.0)
                val camada = CamadaDeFigurinha(nome = nome, origem = Origem(uri, nome, tipo, copia), imagem = imagem,
                    fim = if (tipo == TipoDaOrigem.VIDEO) minOf(duracaoDoVideo(copia!!), (fim - inicio).takeIf { it > 0 } ?: 3.0) else null,
                    edicao = Edicao(zoom = if (comoFundo) 1f else 0.5f),
                    ordem = if (comoFundo) minOf(-1, (camadas.minOfOrNull { it.ordem } ?: 0) - 1) else (camadas.maxOfOrNull { it.ordem } ?: 0) + 1)
                registrar()
                camadas = camadas + camada
                copia?.let { copiasRetidas += it }
                camadaSelecionada = camada.id
                if (tipo != TipoDaOrigem.IMAGEM) {
                    animada = true
                    if (fim <= inicio) fim = inicio + 3.0
                }
                atualizarPrevia()
            } catch (erro: CancellationException) { copia?.delete(); throw erro }
            catch (erro: Exception) { copia?.delete(); aviso = erro.message }
            finally {
                if (descartarAoAbrir && uri.scheme == "file") uri.path?.let { File(it).delete() }
                ocupado = null
            }
        }
    }

    private fun composicao(): List<CamadaDeFigurinha> {
        val principal = basePrincipal ?: return emptyList()
        return listOf(CamadaDeFigurinha(id = "principal", nome = origem?.nome.orEmpty(), origem = origem,
            imagem = principal, mascara = mascaraPrincipal, mascaraManual = mascaraManualPrincipal, edicao = edicaoPrincipal, ordem = 0)) + camadas
    }

    fun mudar(nova: Edicao) {
        if (nova == edicao) return
        val anterior = edicao
        val campo = when {
            nova.copy(zoom = anterior.zoom) == anterior -> "zoom"
            nova.copy(deslocamentoX = anterior.deslocamentoX) == anterior -> "deslocamentoX"
            nova.copy(deslocamentoY = anterior.deslocamentoY) == anterior -> "deslocamentoY"
            nova.copy(giro = anterior.giro) == anterior -> "giro"
            nova.copy(inclinacaoX = anterior.inclinacaoX) == anterior -> "inclinacaoX"
            nova.copy(inclinacaoY = anterior.inclinacaoY) == anterior -> "inclinacaoY"
            nova.copy(opacidade = anterior.opacidade) == anterior -> "opacidade"
            nova.copy(brilho = anterior.brilho) == anterior -> "brilho"
            nova.copy(contraste = anterior.contraste) == anterior -> "contraste"
            nova.copy(saturacao = anterior.saturacao) == anterior -> "saturacao"
            nova.copy(texto = anterior.texto) == anterior -> "texto"
            nova.copy(tamanhoDoTexto = anterior.tamanhoDoTexto) == anterior -> "tamanhoDoTexto"
            nova.copy(larguraDoContorno = anterior.larguraDoContorno) == anterior -> "larguraDoContorno"
            nova.copy(duracaoEntrada = anterior.duracaoEntrada) == anterior -> "duracaoEntrada"
            nova.copy(duracaoSaida = anterior.duracaoSaida) == anterior -> "duracaoSaida"
            else -> ""
        }
        registrar(if (campo.isEmpty()) "" else "edicao:$camadaSelecionada:$campo")
        val ligouRemocao = nova.removerFundo && !edicao.removerFundo
        edicao = nova
        if (ligouRemocao && mascara == null) {
            val id = camadaSelecionada
            viewModelScope.launch {
                ocupado = "Removendo o fundo…"
                try { calcularMascara(id) } finally { ocupado = null }
                atualizarPrevia()
            }
        } else {
            atualizarPrevia()
        }
    }

    /** Um efeito só existe em movimento: a figurinha vira animada e a prévia passa a tocar. */
    fun mudarEfeito(nova: Edicao) {
        if (!podeUsarEfeitos) return
        mudar(nova)
        if (temEfeitos) {
            animada = true
            tocarEfeito()
        } else {
            if (!temAnimacao) animada = false
            pararEfeito()
        }
    }

    var tocandoEfeito by mutableStateOf(false)
        private set
    private var trabalhoDoEfeito: Job? = null
    private var comecoDoEfeito = 0L
    /** O som tocando junto com a prévia ao vivo (o mesmo que o Salvar grava). */
    private var somDaPreviaAoVivo: android.media.MediaPlayer? = null
    private var arquivoDoSomAoVivo: File? = null

    /**
     * Toca a composição na prévia, em laço, com o estado mais recente: trocar de efeito aparece
     * na hora. Cada quadro só sai depois do anterior; se o desenho demora, o relógio pula quadros.
     */
    fun tocarEfeito() {
        comecoDoEfeito = SystemClock.elapsedRealtime()
        if (tocandoEfeito) return
        tocandoEfeito = true
        trabalhoDoEfeito = viewModelScope.launch {
            try {
                tocarSomDaPrevia()
                while (true) {
                    val lista = composicao()
                    if (lista.isEmpty()) break
                    val antes = SystemClock.elapsedRealtime()
                    val segundo = ((antes - comecoDoEfeito) / 1000.0 % duracaoDaComposicao).toFloat()
                    val desenho = desenharInstante(lista, segundo, null)
                    ensureActive()
                    tempoDaPrevia = segundo
                    previa = desenho
                    delay((1000L / quadrosPorSegundo - (SystemClock.elapsedRealtime() - antes)).coerceAtLeast(1))
                }
            } catch (erro: CancellationException) { throw erro }
            catch (erro: Exception) { aviso = "Não foi possível tocar o efeito: ${erro.message}" }
            finally { tocandoEfeito = false }
        }
    }

    private fun cancelarEfeito() {
        trabalhoDoEfeito?.cancel()
        tocandoEfeito = false
        pararSomDaPrevia()
    }

    /**
     * Prepara o som da figurinha (mesmo trecho, efeitos e laço do Salvar) e começa a tocar junto
     * com o primeiro quadro: o relógio da prévia recomeça no instante em que o som sai.
     */
    private suspend fun tocarSomDaPrevia() {
        pararSomDaPrevia()
        if (som == null) return
        val (bruto, trecho, ciclo) = somParaTocar() ?: return
        val laco = if (saiAnimada) ciclo else null
        val arquivo = runCatching { editorDeSom.processar(bruto, trecho, laco, File.createTempFile("previa-ao-vivo-", ".opus", contexto.cacheDir)) }
            .getOrElse { if (it is CancellationException) throw it; return }
        arquivoDoSomAoVivo = arquivo
        withContext(Dispatchers.Main) {
            somDaPreviaAoVivo = runCatching {
                android.media.MediaPlayer().apply {
                    setDataSource(arquivo.absolutePath)
                    isLooping = laco != null
                    prepare()
                    start()
                }
            }.getOrNull()
            comecoDoEfeito = SystemClock.elapsedRealtime()
        }
    }

    private fun pararSomDaPrevia() {
        somDaPreviaAoVivo?.runCatching { stop(); release() }
        somDaPreviaAoVivo = null
        arquivoDoSomAoVivo?.delete()
        arquivoDoSomAoVivo = null
    }

    /** Volta à figura parada, a que se edita (com fade in, o instante 0 seria uma tela vazia). */
    fun pararEfeito() {
        if (!tocandoEfeito) return
        cancelarEfeito()
        instanteEscolhido = false
        previaPorCamada = false
        tempoDaPrevia = 0f
        atualizarPrevia()
    }

    private suspend fun calcularMascara(id: String?) {
        val versao = versaoDoEditor
        val imagem = if (id == null) basePrincipal else camadas.firstOrNull { it.id == id }?.imagem
        imagem ?: return
        try {
            val recorte = withContext(Dispatchers.Default) { Fundo.mascara(imagem) }
            if (versao != versaoDoEditor || (if (id == null) basePrincipal else camadas.firstOrNull { it.id == id }?.imagem) !== imagem) {
                recorte.recycle()
                return
            }
            if (id == null) { mascaraPrincipal = recorte; mascaraManualPrincipal = false }
            else camadas = camadas.map { if (it.id == id) it.copy(mascara = recorte, mascaraManual = false) else it }
        } catch (erro: CancellationException) {
            throw erro
        } catch (erro: Exception) {
            if (versao != versaoDoEditor) return
            aviso = erro.message
            if (id == null) edicaoPrincipal = edicaoPrincipal.copy(removerFundo = false)
            else camadas = camadas.map { if (it.id == id) it.copy(edicao = it.edicao.copy(removerFundo = false)) else it }
        }
    }

    /**
     * O pincel: apaga (ou devolve) a figura em volta do ponto tocado. `x` e `y` são frações
     * (0..1) da imagem base; `raio` também, em relação ao lado maior.
     */
    fun pincelar(x: Float, y: Float, raio: Float, apagar: Boolean, deX: Float = x, deY: Float = y) {
        val imagem = base ?: return
        if (x !in 0f..1f || y !in 0f..1f || raio <= 0) return
        registrar("pincel:$camadaSelecionada")
        val atual = mascara ?: Fundo.mascaraCheia(imagem.width, imagem.height)
        // A prévia pode estar lendo a máscara anterior em outra thread.
        val editavel = atual.copy(Bitmap.Config.ARGB_8888, true)
        val tela = android.graphics.Canvas(editavel)
        val tinta = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            strokeWidth = raio * maxOf(imagem.width, imagem.height) * 2
            strokeCap = android.graphics.Paint.Cap.ROUND
            if (apagar) xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
        }
        tela.drawLine(deX * imagem.width, deY * imagem.height, x * imagem.width, y * imagem.height, tinta)
        tela.drawCircle(x * imagem.width, y * imagem.height, raio * maxOf(imagem.width, imagem.height), tinta)
        mascara = editavel
        if (camadaSelecionada == null) mascaraManualPrincipal = true
        else camadas = camadas.map { if (it.id == camadaSelecionada) it.copy(mascaraManual = true) else it }
        if (!edicao.removerFundo) edicao = edicao.copy(removerFundo = true)
        atualizarPrevia()
    }

    /** O pincel a partir da prévia: (x, y) e `raio` em frações da figurinha de 512×512. */
    fun pincelarNaPrevia(x: Float, y: Float, raio: Float, apagar: Boolean, deX: Float = x, deY: Float = y) {
        val imagem = base ?: return
        val (ix, iy, ir) = renderizador.pontoNaImagem(x, y, raio, imagem.width, imagem.height, edicao)
        val (anteriorX, anteriorY, _) = renderizador.pontoNaImagem(deX, deY, raio, imagem.width, imagem.height, edicao)
        pincelar(ix, iy, ir, apagar, anteriorX, anteriorY)
    }

    /**
     * Redesenha a prévia acompanhando o dedo. Enquanto um desenho está em curso, os gestos só
     * marcam que há mudança; ao terminar, o próximo já sai com o estado mais recente. Assim a
     * imagem se move em tempo real (um quadro por desenho) sem acumular trabalho. Cancelar e
     * esperar a cada evento, como antes, deixava a prévia parada até o dedo soltar.
     */
    fun atualizarPrevia() {
        if (tocandoEfeito) return
        previaPendente = true
        if (trabalhoDaPrevia?.isActive == true && desenhandoPrevia) return
        trabalhoDaPrevia?.cancel()
        trabalhoDaPrevia = viewModelScope.launch {
            desenhandoPrevia = true
            try {
                while (previaPendente) {
                    previaPendente = false
                    val lista = composicao()
                    if (lista.isEmpty()) break
                    val segundo = tempoDaPrevia
                    val cursores = if (previaPorCamada) cursoresDasCamadas else null
                    val desenho = if (instanteEscolhido) desenharInstante(lista, segundo, cursores)
                    else withContext(Dispatchers.Default) { compositor.desenhar(lista.comFalas(null), corDeFundo, corFinalDoFundo) }
                    ensureActive()
                    if (segundo == tempoDaPrevia && cursores == (if (previaPorCamada) cursoresDasCamadas else null)) previa = desenho else desenho.recycle()
                }
            } catch (erro: CancellationException) { throw erro }
            catch (erro: Exception) { aviso = "Não foi possível atualizar a prévia: ${erro.message}" }
            finally {
                desenhandoPrevia = false
            }
        }
    }
    private var previaPendente = false
    private var desenhandoPrevia = false

    fun mostrarInstante(segundos: Float) {
        if (!segundos.isFinite()) return
        cancelarEfeito()
        tempoDaPrevia = segundos.coerceIn(0f, duracaoDaComposicao.toFloat())
        cursoresDasCamadas = composicao().associate { it.id to tempoDaPrevia }
        previaPorCamada = false
        instanteEscolhido = true
        atualizarPrevia()
    }

    /** O quadro escolhido também é a base visual dos ajustes seguintes. */
    private suspend fun desenharInstante(lista: List<CamadaDeFigurinha>, segundos: Float, cursores: Map<String, Float>?): Bitmap {
        val temporarios = mutableListOf<Bitmap>()
        try {
            val quadros = lista.mapNotNull { camada ->
                val trecho = trechoDe(camada)
                if (trecho == null) camada else {
                    val sequencia = quadrosDoTrecho(trecho) { ocupado = CONVERTENDO_PARA_A_PREVIA }
                    val tempo = cursores?.get(camada.id) ?: if (cursores != null) 0f else segundos
                    val indice = TempoDaCamada.indice(tempo.toDouble(), trecho.duracao, sequencia.porSegundo, sequencia.arquivos.size,
                        repetir = camada.origem?.tipo == TipoDaOrigem.GIF,
                        ultimoNaBorda = cursores != null || kotlin.math.abs(segundos - duracaoDaComposicao) < .0001,
                        arredondar = true,
                        inspecionar = cursores != null && camada.id == (camadaSelecionada ?: "principal")) ?: return@mapNotNull null
                    val quadro = withContext(Dispatchers.IO) { lerQuadro(sequencia, indice, camada) }
                    temporarios += quadro
                    val recorte = if (camada.mascaraManual) camada.mascara else if (camada.edicao.removerFundo) Fundo.mascara(quadro).also { temporarios += it } else null
                    camada.copy(imagem = quadro, mascara = recorte)
                }
            }
            // O player de uma camada inspeciona a mídia dela: os efeitos ficam na composição.
            val instante = if (cursores == null && saiAnimada) InstanteDosEfeitos(segundos.toDouble(), duracaoDaComposicao, quadrosPorSegundo, fimDosVideos()) else null
            // Pelo player de uma camada, o tempo da legenda é o do cursor dela; a legenda em ajuste não some.
            val tempoDaLegenda = if (cursores == null) segundos else cursores[camadaSelecionada ?: "principal"] ?: cursores["principal"] ?: 0f
            val visiveis = quadros.comFalas(tempoDaLegenda.toDouble(), camadaSelecionada.takeIf { cursores != null })
            return withContext(Dispatchers.Default) { compositor.desenhar(visiveis, corDeFundo, corFinalDoFundo, instante) }
        } finally {
            if (ocupado == CONVERTENDO_PARA_A_PREVIA) ocupado = null
            temporarios.forEach { it.recycle() }
        }
    }

    // ---- Salvar no pacote ----

    fun pacotesCompativeis(): List<PacoteDeFigurinhas> = lista.filter { it.animado == saiAnimada && !it.cheio }

    /** O pacote da figurinha reaberta no editor. */
    val pacoteEmEdicao: PacoteDeFigurinhas? get() = editando?.let { (id, _) -> lista.firstOrNull { it.id == id } }

    /**
     * Gera a figurinha (estática ou animada) e põe no pacote escolhido, ou num novo com
     * `nomeDoNovo`. No fim abre o pacote, pronto para ir ao WhatsApp. Reeditando, troca a
     * figurinha aberta; com `comoNova`, acrescenta outra e a aberta fica como estava.
     */
    fun salvar(destino: PacoteDeFigurinhas?, nomeDoNovo: String, comoNova: Boolean = false) {
        if (origem == null) return
        if (gravandoSom || trabalhandoNoSom != null) {
            aviso = "Termine a gravação ou aguarde o áudio antes de salvar."
            return
        }
        if (dublando != null) {
            aviso = "A dublagem ainda está em andamento. Espere terminar, ou cancele na aba Dublagem, antes de salvar."
            return
        }
        pararEfeito()
        trabalho?.cancel()
        trabalho = viewModelScope.launch {
            ocupado = "Gerando a figurinha…"
            progresso = 0
            restante = null
            andamento = Andamento()
            try {
                var encurtada: Double? = null
                var segundosReais: Double? = null
                val pronta = previaFinal?.takeIf { it.assinatura == assinatura() }
                val webp = when {
                    pronta != null -> withContext(Dispatchers.IO) { pronta.arquivo.readBytes() }.also { segundosReais = pronta.segundos; if (pronta.encurtada) encurtada = pronta.segundos }
                    saiAnimada -> gerarAnimadaEmCamadas().also { segundosReais = it.segundos; if (it.encurtada) encurtada = it.segundos }.webp
                    else -> gerarEstatica()
                }
                // O som que tocou na prévia final é o que vai para o pacote, sem codificar de novo.
                val somPronto = pronta?.som?.takeIf { som != null && it.isFile }
                val opus = if (somPronto != null) withContext(Dispatchers.IO) { somPronto.readBytes().also { OpusDaFigurinha.validar(it) } }
                else som?.let {
                    relatar(0.98, "Preparando o som para o WhatsApp…")
                    // O laço do som do vídeo usa a duração real da animação, também quando ela encurtou.
                    val (bruto, trecho, laco) = somParaTocar(if (saiAnimada) segundosReais else null)
                        ?: throw ErroDeConversao("Escolha o som de novo.")
                    editorDeSom.exportar(bruto, trecho, if (saiAnimada) laco else null)
                }
                val alvo = editando.takeUnless { comoNova }
                val copiaDeOutra = comoNova && editando != null
                val (atualizado, arquivo) = if (alvo != null) {
                    val pacote = pacotes.ler(alvo.first) ?: throw ErroDeConversao("O pacote desta figurinha não existe mais.")
                    val figurinha = pacote.figurinhas.firstOrNull { it.arquivo == alvo.second } ?: throw ErroDeConversao("A figurinha saiu do pacote.")
                    if (pacote.animado != saiAnimada) throw ErroDeConversao(
                        if (pacote.animado) "Este pacote é de figurinhas animadas: deixe a figurinha animada." else "Este pacote é de figurinhas estáticas: deixe a figurinha estática.")
                    withContext(Dispatchers.IO) { pacotes.substituir(pacote, figurinha, webp, emojis, opus) } to figurinha.arquivo
                } else {
                    val pacote = destino?.let { pacotes.ler(it.id) } ?: pacotes.criar(nomeDoNovo, saiAnimada)
                    val novo = withContext(Dispatchers.IO) { pacotes.adicionar(pacote, webp, emojis, opus) }
                    novo to novo.figurinhas.last().arquivo
                }
                relatar(0.99, "Guardando para editar depois…")
                val projeto = runCatching { guardarProjeto(atualizado, arquivo) }.onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    android.util.Log.w("Figurinhas", "projeto não guardado", it)
                }
                WhatsApp.avisarMudanca(contexto)
                recarregar()
                pacoteAberto = atualizado
                fecharEditor()
                aviso = (if (projeto.isFailure) "Figurinha salva, mas não foi possível guardar a edição para reabrir."
                else if (alvo != null) traduz("Figurinha atualizada em “{0}”.", atualizado.nome)
                else if (copiaDeOutra) traduz("Figurinha nova salva em “{0}”. A antiga continua como estava.", atualizado.nome)
                else if (atualizado.prontoParaWhatsApp) "Figurinha salva em “${atualizado.nome}”."
                else "Figurinha salva. ${if (atualizado.faltam == 1) "Falta" else "Faltam"} ${atualizado.faltam} para o WhatsApp aceitar o pacote (mínimo ${Regras.MINIMO}).") +
                    (encurtada?.let {
                        " Para manter $quadrosPorSegundo quadros/s, ela ficou com ${"%.1f".format(it)} s: a animação tem movimento demais para os 500 KB do WhatsApp."
                    } ?: "")
            } catch (erro: Exception) {
                aviso = erro.message ?: "Não deu para gerar a figurinha."
            } finally {
                ocupado = null
                progresso = null
                restante = null
            }
        }
    }

    private suspend fun gerarEstatica(): ByteArray = withContext(Dispatchers.Default) {
        if (basePrincipal == null) throw ErroDeConversao("Nada para salvar.")
        relatar(0.2, "Desenhando a figurinha…")
        // O Salvar pode acontecer antes da carga assíncrona do quadro inicial da camada.
        val temporarios = mutableListOf<Bitmap>()
        val desenho = try {
            val quadros = composicao().map { camada ->
                if (camada.origem?.tipo != TipoDaOrigem.VIDEO) camada else {
                    val comeco = if (camada.id == "principal") inicio else camada.inicio
                    val imagem = Producao.quadro(contexto, camada.origem.copia!!, comeco).also { temporarios += it }
                    val mascara = if (camada.mascaraManual) camada.mascara
                        else if (camada.edicao.removerFundo) Fundo.mascara(imagem).also { temporarios += it } else null
                    camada.copy(imagem = imagem, mascara = mascara)
                }
            }
            compositor.desenhar(quadros.comFalas(null), corDeFundo, corFinalDoFundo)
        } finally { temporarios.forEach { it.recycle() } }
        relatar(0.6, "Compactando para o WhatsApp (até 100 KB)…")
        try { Producao.estatica(desenho) } finally { desenho.recycle() }
    }

    private suspend fun gerarAnimadaEmCamadas(): Producao.Animada {
        val lista = composicao().filter { it.visivel }
        val taxa = quadrosPorSegundo
        val extraidos = mutableMapOf<String, Producao.Quadros>()
        val pasta = File.createTempFile("composicao-", "", contexto.cacheDir).apply { delete(); mkdirs() }
        try {
            // 1. O vídeo de cada camada vira uma versão leve (uma vez por trecho; a prévia do
            //    instante pode já ter feito isso).
            for ((indice, camada) in lista.withIndex()) {
                val trecho = trechoDe(camada) ?: continue
                extraidos[camada.id] = quadrosDoTrecho(trecho) {
                    relatar((indice + it) / lista.size * 0.2, "Convertendo o vídeo para uma versão leve…")
                }
            }
            // 2. A composição, vários quadros de uma vez (um por núcleo, até 4): cada quadro é
            //    independente e desenhar é a parte mais longa.
            val crus = Producao.QuadrosCrus(File(pasta, "composicao.argb"), taxa)
            val total = TempoDaCamada.quadrosDaAnimacao(duracaoDaComposicao, taxa, lista.filter { it.origem?.tipo == TipoDaOrigem.VIDEO }
                .mapNotNull { camada -> extraidos[camada.id]?.let { trechoDe(camada)!!.duracao to it.arquivos.size } })
            // Os efeitos de saída terminam no último quadro que existe, não no fim pedido.
            val duracao = minOf(duracaoDaComposicao, total.toDouble() / taxa)
            val fins = fimDosVideos().mapValues { minOf(it.value, duracao) }
            val paralelos = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            crus.use {
                var feitos = 0
                (0 until total).chunked(paralelos).forEach { lote ->
                    val prontos = coroutineScope {
                        lote.map { indice ->
                            async(Dispatchers.Default) { comporQuadro(lista, extraidos, indice, taxa, InstanteDosEfeitos(indice.toDouble() / taxa, duracao, taxa, fins)) }
                        }.awaitAll()
                    }
                    withContext(Dispatchers.IO) { prontos.forEach { desenho -> try { crus.gravar(desenho) } finally { desenho.recycle() } } }
                    feitos += lote.size
                    relatar(0.2 + 0.5 * feitos / total, "Compondo quadro $feitos de $total…")
                }
            }
            return Producao.animada(contexto, crus, repeticoes) { relatar(0.7 + it * 0.3, "Compactando para o WhatsApp…") }
        } finally {
            pasta.deleteRecursively()
        }
    }

    private suspend fun comporQuadro(lista: List<CamadaDeFigurinha>, extraidos: Map<String, Producao.Quadros>, indice: Int, taxa: Int, instante: InstanteDosEfeitos): Bitmap {
        val temporarios = mutableListOf<Bitmap>()
        try {
            val quadros = lista.mapNotNull { camada ->
                val sequencia = extraidos[camada.id]
                if (sequencia == null) camada else {
                    val trecho = trechoDe(camada)!!
                    val n = TempoDaCamada.indice(indice.toDouble() / taxa, trecho.duracao, sequencia.porSegundo, sequencia.arquivos.size,
                        repetir = camada.origem?.tipo == TipoDaOrigem.GIF) ?: return@mapNotNull null
                    val imagem = lerQuadro(sequencia, n, camada)
                    temporarios += imagem
                    val recorte = if (camada.mascaraManual) camada.mascara
                    else if (camada.edicao.removerFundo) Fundo.mascara(imagem).also { temporarios += it } else null
                    camada.copy(imagem = imagem, mascara = recorte)
                }
            }
            return compositor.desenhar(quadros.comFalas(instante.tempo), corDeFundo, corFinalDoFundo, instante)
        } finally {
            temporarios.forEach { it.recycle() }
        }
    }

    /** Onde cada vídeo acaba: depois disso a camada some, e a saída dela precisa ter terminado. */
    private fun fimDosVideos(): Map<String, Double> = composicao().filter { it.origem?.tipo == TipoDaOrigem.VIDEO }
        .mapNotNull { camada -> trechoDe(camada)?.let { camada.id to it.duracao } }.toMap()

    // ---- A versão leve de cada trecho de vídeo ----

    /** O trecho que uma camada de vídeo ou GIF usa: arquivo, começo, duração e lado dos quadros. */
    private data class Trecho(val arquivo: File, val comeco: Double, val duracao: Double, val lado: Int, val transparencia: Boolean, val porSegundo: Int)

    private fun trechoDe(camada: CamadaDeFigurinha): Trecho? {
        val origem = camada.origem ?: return null
        val arquivo = origem.copia ?: return null
        val comeco = if (camada.id == "principal") inicio else camada.inicio
        val duracao = if (camada.id == "principal") fim - inicio else camada.fim?.minus(camada.inicio) ?: (fim - inicio)
        return Trecho(arquivo, comeco, duracao.coerceIn(0.2, 10.0),
            Producao.ladoDosQuadros(camada.edicao.zoom), origem.tipo != TipoDaOrigem.VIDEO, quadrosPorSegundo)
    }

    private val trechos = mutableMapOf<Trecho, Producao.Quadros>()
    private val travaDosTrechos = Mutex()

    /**
     * A versão leve do trecho: convertida uma vez e reaproveitada pela prévia do instante e
     * pela figurinha. Um trecho igual com lado maior (zoom maior) também serve.
     */
    private suspend fun quadrosDoTrecho(trecho: Trecho, aoAvancar: (Double) -> Unit): Producao.Quadros =
        travaDosTrechos.withLock {
            trechos.entries.firstOrNull { (t, q) -> t.copy(lado = trecho.lado) == trecho && t.lado >= trecho.lado && q.arquivos.all { it.isFile } }
                ?.let { return@withLock it.value }
            // Outro trecho do mesmo arquivo não volta a ser usado: sai do cache.
            trechos.keys.filter { it.arquivo == trecho.arquivo }.forEach(::esquecerTrecho)
            aoAvancar(0.0)
            val quadros = Producao.quadros(contexto, trecho.arquivo, trecho.comeco, trecho.comeco + trecho.duracao,
                trecho.transparencia, trecho.lado, trecho.porSegundo, aoAvancar)
            trechos[trecho] = quadros
            quadros
        }

    private fun esquecerTrecho(trecho: Trecho) {
        trechos.remove(trecho)?.arquivos?.firstOrNull()?.parentFile?.deleteRecursively()
    }

    private fun lerQuadro(sequencia: Producao.Quadros, posicao: Int, camada: CamadaDeFigurinha): Bitmap =
        android.graphics.BitmapFactory.decodeFile(sequencia.arquivos[posicao.coerceIn(0, sequencia.arquivos.lastIndex)].absolutePath)
            ?: throw ErroDeConversao("Não deu para abrir um quadro da camada ${camada.nome}.")

    fun cancelar() {
        cancelarEfeito()
        restante = null
        trabalho?.cancel()
        trabalhoDaBase?.cancel()
        trabalhosDasCamadas.values.forEach { it.cancel() }; trabalhosDasCamadas.clear()
        ocupado = null
        progresso = null
    }

    fun fecharEditor() {
        limparEditor()
        origem?.copia?.delete()
        origem = null
        editando = null
    }

    private fun limparEditor() {
        // Sair da figurinha descarta a dublagem que era só dela.
        if (dublando != null) DublagensDosEstudios.cancelar()
        sessao = java.util.UUID.randomUUID().toString()
        pedidas.clear()
        abaDoEditor = "ENQUADRAR"
        removerSom()
        cancelarEfeito()
        historico.limpar(); atualizarHistorico()
        copiasRetidas.forEach { it.delete() }; copiasRetidas.clear()
        versaoDoEditor++
        trabalhoDaBase?.cancel()
        trabalhoDaPrevia?.cancel()
        trechos.keys.toList().forEach(::esquecerTrecho)
        previaFinal?.let { it.arquivo.delete(); it.som?.delete() }
        previaFinal = null
        exibindoPreviaFinal = false
        guias = emptyList()
        mostrandoGuias = false
        camadas.forEach { it.origem?.copia?.delete() }
        camadas = emptyList()
        camadaSelecionada = null
        corDeFundo = android.graphics.Color.TRANSPARENT
        corFinalDoFundo = null
        tempoDaPrevia = 0f
        instanteEscolhido = false
        previaPorCamada = false
        cursoresDasCamadas = emptyMap()
        duracaoEscolhida = null
        repeticoes = 0
        base = null
        mascara = null
        mascaraManualPrincipal = false
        previa = null
        edicao = Edicao()
        emojis = listOf(Pacotes.EMOJI_PADRAO)
    }

    // ---- Guias do enquadramento ----

    /**
     * O tamanho da imagem de uma camada como o renderizador a vê: a textura justa do texto, o
     * pedaço recortado, ou a mídia inteira.
     */
    private fun medidas(camada: CamadaDeFigurinha, edicao: Edicao = camada.edicao): Pair<Int, Int> {
        val recorte = edicao.recorte?.takeIf { it.valido }
        return when {
            camada.texto -> renderizador.texturaDoTexto(edicao).let { it.width to it.height }
            recorte != null -> recorte.medidas(camada.imagem.width, camada.imagem.height)
            else -> camada.imagem.width to camada.imagem.height
        }
    }

    /** A edição como as guias a medem: no texto, o zoom vira o da textura (ver [Renderizador.zoomDoTexto]). */
    private fun edicaoNasGuias(camada: CamadaDeFigurinha, edicao: Edicao): Edicao =
        if (!camada.texto) edicao else edicao.copy(zoom = renderizador.zoomDoTexto(renderizador.texturaDoTexto(edicao), edicao))

    private fun referencias(): List<Guias.Caixa> {
        val atual = camadaSelecionada ?: "principal"
        return composicao().filter { it.visivel && it.id != atual }
            .mapNotNull { camada -> medidas(camada).let { (w, h) -> Guias.caixa(w, h, edicaoNasGuias(camada, camada.edicao)) } }
    }

    private fun selecionadaNaComposicao(): CamadaDeFigurinha? = composicao().firstOrNull { it.id == (camadaSelecionada ?: "principal") }

    fun iniciarGesto() {
        pararEfeito()
        iniciarAlteracao()
        trabalhoDasGuias?.cancel()
        mostrandoGuias = true
    }

    /** O dedo propôs `bruta`: encaixa nas guias próximas e aplica. `girando`: o gesto já girou a imagem. */
    fun moverPorGesto(bruta: Edicao, girando: Boolean = false) {
        val camada = selecionadaNaComposicao() ?: return mudar(bruta)
        val (w, h) = medidas(camada, bruta)
        val alinhamento = Guias.alinhar(edicaoNasGuias(camada, bruta), w, h, referencias())
        guias = alinhamento.guias
        giroReto = alinhamento.reta && girando
        // O encaixe só mexe em posição e giro; o zoom continua o do gesto.
        mudar(alinhamento.edicao.copy(zoom = bruta.zoom))
    }

    fun terminarGesto() { terminarAlteracao(); esconderGuiasDepois(700) }

    /** Mudança pelos controles (deslizantes, botões): sem encaixe, mas as guias mostram onde está. */
    fun ajustar(nova: Edicao) {
        val girou = nova.giro != edicao.giro
        mudar(nova)
        val camada = selecionadaNaComposicao() ?: return
        val (w, h) = medidas(camada, nova)
        guias = Guias.caixa(w, h, edicaoNasGuias(camada, nova))?.let { Guias.guiasDe(it, referencias()) }.orEmpty()
        giroReto = girou && nova.giro % 90 == 0
        mostrandoGuias = true
        esconderGuiasDepois(1200)
    }

    private fun esconderGuiasDepois(ms: Long) {
        trabalhoDasGuias?.cancel()
        trabalhoDasGuias = viewModelScope.launch {
            delay(ms)
            mostrandoGuias = false
            guias = emptyList()
        }
    }

    /** Preencher: a imagem cobre a figurinha 1×1 inteira, centralizada e reta. Depois dá para ajustar. */
    fun preencher() {
        val camada = selecionadaNaComposicao() ?: return
        val (w, h) = medidas(camada)
        val atual = camada.edicao
        // No texto, o zoom das guias é o da textura: converte de volta para o zoom do objeto.
        val fator = if (camada.texto) edicaoNasGuias(camada, atual).zoom / atual.zoom else 1f
        ajustar(atual.copy(zoom = Guias.zoomParaPreencher(w, h, atual) / fator, deslocamentoX = 0f, deslocamentoY = 0f,
            giro = if (atual.giro % 90 == 0) atual.giro else 0, inclinacaoX = 0f, inclinacaoY = 0f))
    }

    // ---- Prévia final ----

    /** Tudo o que muda a figurinha gerada: se nada mudou desde a prévia final, o Salvar a reaproveita. */
    private fun assinatura(): Any = listOf(composicao(), corDeFundo, corFinalDoFundo, inicio, fim, duracaoEscolhida, saiAnimada, quadrosPorSegundo, repeticoes, som)

    /** Gera a figurinha exatamente como o Salvar faria e mostra (animada, com duração e tamanho). */
    fun verComoFica() {
        if (origem == null) return
        pararEfeito()
        trabalho?.cancel()
        trabalho = viewModelScope.launch {
            ocupado = "Montando a figurinha…"
            progresso = 0
            restante = null
            andamento = Andamento()
            try {
                val assinada = assinatura()
                val animadaAgora = saiAnimada
                val gerada = if (animadaAgora) gerarAnimadaEmCamadas() else Producao.Animada(gerarEstatica(), 0.0, false)
                val arquivo = File.createTempFile("previa-final-", ".webp", contexto.cacheDir)
                withContext(Dispatchers.IO) { arquivo.writeBytes(gerada.webp) }
                // O som da prévia é o mesmo que o Salvar grava: mesmo trecho, efeitos e laço.
                var laco: Double? = null
                val somDaPrevia = som?.let {
                    ocupado = "Preparando o som…"
                    val (bruto, trecho, ciclo) = somParaTocar(if (animadaAgora) gerada.segundos else null) ?: return@let null
                    laco = if (animadaAgora) ciclo else null
                    editorDeSom.processar(bruto, trecho, laco, File.createTempFile("previa-final-", ".opus", contexto.cacheDir))
                }
                previaFinal?.let { it.arquivo.delete(); it.som?.delete() }
                previaFinal = PreviaFinal(arquivo, gerada.segundos, gerada.webp.size, quadrosPorSegundo, animadaAgora, gerada.encurtada, assinada,
                    somDaPrevia, laco != null)
                exibindoPreviaFinal = true
            } catch (erro: CancellationException) {
                throw erro
            } catch (erro: Exception) {
                aviso = erro.message ?: "Não deu para montar a prévia."
            } finally {
                ocupado = null
                progresso = null
                restante = null
            }
        }
    }

    // ---- Editar de novo uma figurinha do pacote ----

    fun podeEditar(pacote: PacoteDeFigurinhas, figurinha: Figurinha): Boolean =
        File(pacotes.pastaDoProjeto(pacote, figurinha.arquivo), Projetos.ARQUIVO).isFile

    /** Reabre no editor uma figurinha salva com projeto. As mídias vão para cópias de trabalho no cache. */
    fun editar(pacote: PacoteDeFigurinhas, figurinha: Figurinha) {
        trabalho?.cancel()
        trabalho = viewModelScope.launch {
            ocupado = "Abrindo a figurinha…"
            val copias = mutableListOf<File>()
            try {
                val pasta = pacotes.pastaDoProjeto(pacote, figurinha.arquivo)
                val projeto = withContext(Dispatchers.IO) { Projetos.ler(pasta) }
                    ?: throw ErroDeConversao("Esta figurinha foi criada antes de o app guardar a edição: só as novas podem ser editadas de novo.")
                suspend fun copiaDeTrabalho(nome: String): File = withContext(Dispatchers.IO) {
                    File(pasta, nome).copyTo(File.createTempFile("edicao-", "." + nome.substringAfterLast('.'), contexto.cacheDir), overwrite = true)
                }.also { copias += it }
                suspend fun imagem(nome: String): android.graphics.Bitmap = withContext(Dispatchers.IO) {
                    android.graphics.BitmapFactory.decodeFile(File(pasta, nome).absolutePath)
                } ?: throw ErroDeConversao("Não deu para abrir a imagem guardada da figurinha.")
                suspend fun abrirCamada(salva: CamadaSalva, segundos: Double): Pair<Origem?, android.graphics.Bitmap> = when {
                    salva.texto -> null to android.graphics.Bitmap.createBitmap(Regras.LADO, Regras.LADO, android.graphics.Bitmap.Config.ARGB_8888)
                    salva.tipo == TipoDaOrigem.IMAGEM -> Origem(Uri.fromFile(File(pasta, salva.arquivo!!)), salva.nome, TipoDaOrigem.IMAGEM, null) to imagem(salva.arquivo)
                    else -> {
                        val copia = copiaDeTrabalho(salva.arquivo!!)
                        Origem(Uri.fromFile(copia), salva.nome, salva.tipo ?: TipoDaOrigem.VIDEO, copia) to Producao.quadro(contexto, copia, segundos)
                    }
                }

                fecharEditor()
                val (origemPrincipal, basePrincipalNova) = abrirCamada(projeto.principal, projeto.inicio)
                val restauradas = projeto.camadas.map { salva ->
                    val (origemDaCamada, imagemDaCamada) = abrirCamada(salva, salva.inicio)
                    CamadaDeFigurinha(id = salva.id, nome = salva.nome, origem = origemDaCamada, imagem = imagemDaCamada,
                        mascara = salva.mascara?.let { imagem(it) }, mascaraManual = salva.mascara != null,
                        edicao = salva.edicao, visivel = salva.visivel, ordem = salva.ordem, texto = salva.texto,
                        inicio = salva.inicio, fim = salva.fim, falas = salva.falas, fonteDasFalas = salva.fonteDasFalas)
                }
                origem = origemPrincipal
                animada = projeto.animada
                quadrosPorSegundo = projeto.quadrosPorSegundo
                inicio = projeto.inicio
                fim = projeto.fim
                duracaoEscolhida = projeto.duracao
                repeticoes = projeto.repeticoes
                corDeFundo = projeto.corDeFundo
                corFinalDoFundo = projeto.corFinalDoFundo
                emojis = projeto.emojis.ifEmpty { listOf(Pacotes.EMOJI_PADRAO) }
                edicaoPrincipal = projeto.principal.edicao
                basePrincipal = basePrincipalNova
                mascaraPrincipal = projeto.principal.mascara?.let { imagem(it) }
                mascaraManualPrincipal = projeto.principal.mascara != null
                camadas = restauradas
                projeto.som?.let { salvo ->
                    // O som do vídeo guarda o áudio do trecho: começa no mesmo ponto do vídeo guardado.
                    val copia = copiaDeTrabalho(salvo.arquivoOriginal).let { arquivo ->
                        if (!salvo.doVideo) arquivo
                        else File(arquivo.parentFile, "som-video-" + arquivo.name).also { arquivo.renameTo(it); copias += it }
                    }
                    brutoDoSom = SomDoEditor.Bruto(copia, withContext(Dispatchers.IO) {
                        maxOf(salvo.inicio + salvo.duracao, editorDeSom.duracao(copia))
                    })
                    som = salvo
                }
                editando = pacote.id to figurinha.arquivo
                copias.clear() // agora pertencem ao editor, que as apaga ao fechar
                if (edicaoPrincipal.removerFundo && mascaraPrincipal == null) calcularMascara(null)
                restauradas.filter { it.edicao.removerFundo && it.mascara == null }.forEach { calcularMascara(it.id) }
                atualizarPrevia()
            } catch (erro: CancellationException) {
                throw erro
            } catch (erro: Exception) {
                aviso = erro.message ?: "Não deu para abrir a figurinha."
            } finally {
                copias.forEach { it.delete() }
                ocupado = null
            }
        }
    }

    /**
     * Guarda o projeto da figurinha recém-salva, para editar de novo depois: imagens em PNG,
     * GIF como veio e vídeo como trecho leve (só a parte usada). Grava numa pasta temporária e
     * troca no fim, para um projeto antigo nunca ficar pela metade.
     */
    private suspend fun guardarProjeto(pacote: PacoteDeFigurinhas, arquivo: String) {
        val destino = pacotes.pastaDoProjeto(pacote, arquivo)
        val temporaria = File(destino.parentFile, destino.name + ".novo")
        withContext(Dispatchers.IO) { temporaria.deleteRecursively(); temporaria.mkdirs() }
        val duracaoPrincipal = (fim - inicio).coerceIn(0.2, Regras.ANIMADA_MAX_SEGUNDOS)
        val animadaAgora = saiAnimada
        var inicioGuardado = inicio
        var fimGuardado = fim

        suspend fun png(bitmap: android.graphics.Bitmap, nome: String): String = withContext(Dispatchers.IO) {
            File(temporaria, nome).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            nome
        }
        suspend fun midia(camada: CamadaDeFigurinha, prefixo: String, comeco: Double, segundos: Double = duracaoPrincipal): String? {
            val origemDaCamada = camada.origem
            return when {
                camada.texto -> null
                origemDaCamada == null || origemDaCamada.tipo == TipoDaOrigem.IMAGEM -> png(camada.imagem, "$prefixo.png")
                origemDaCamada.tipo == TipoDaOrigem.GIF -> withContext(Dispatchers.IO) {
                    origemDaCamada.copia!!.copyTo(File(temporaria, "$prefixo.gif"), overwrite = true); "$prefixo.gif"
                }
                else -> {
                    Producao.trechoParaOProjeto(contexto, origemDaCamada.copia!!, comeco, if (animadaAgora) segundos else 0.5, File(temporaria, "$prefixo.mp4"))
                    "$prefixo.mp4"
                }
            }
        }

        val lista = composicao()
        val principal = lista.first { it.id == "principal" }
        val arquivoPrincipal = midia(principal, "principal", inicio)
        if (principal.origem?.tipo == TipoDaOrigem.VIDEO) { inicioGuardado = 0.0; fimGuardado = if (animadaAgora) duracaoPrincipal else 0.5 }
        val salvas = lista.filter { it.id != "principal" }.mapIndexed { indice, camada ->
            val video = camada.origem?.tipo == TipoDaOrigem.VIDEO
            val segundos = (camada.fim?.minus(camada.inicio) ?: duracaoPrincipal).coerceIn(0.2, 10.0)
            CamadaSalva(camada.id, camada.nome, camada.origem?.tipo ?: if (camada.texto) null else TipoDaOrigem.IMAGEM,
                midia(camada, "camada-$indice", camada.inicio, segundos),
                camada.mascara?.takeIf { camada.mascaraManual }?.let { png(it, "camada-$indice-mascara.png") },
                camada.edicao, camada.visivel, camada.ordem, camada.texto,
                inicio = if (video) 0.0 else camada.inicio,
                fim = if (video) { if (animadaAgora) segundos else 0.5 } else camada.fim,
                falas = camada.falas, fonteDasFalas = camada.fonteDasFalas)
        }
        val projeto = ProjetoSalvo(
            animada = animadaAgora, quadrosPorSegundo = quadrosPorSegundo, inicio = inicioGuardado, fim = fimGuardado,
            corDeFundo = corDeFundo, corFinalDoFundo = corFinalDoFundo, emojis = emojis,
            principal = CamadaSalva("principal", principal.nome, principal.origem?.tipo ?: TipoDaOrigem.IMAGEM, arquivoPrincipal,
                principal.mascara?.takeIf { principal.mascaraManual }?.let { png(it, "principal-mascara.png") }, principal.edicao),
            camadas = salvas,
            duracao = duracaoEscolhida,
            repeticoes = repeticoes,
            som = som?.let { atual ->
                if (atual.doVideo) {
                    // O vídeo guardado no projeto é só a imagem: o áudio do trecho vai num arquivo próprio,
                    // do início do corte da camada, como o vídeo guardado.
                    val (video, ini, fimDaCamada) = trechoDaCamadaDoSom(atual.camada) ?: return@let null
                    val bruto = brutoDoSom?.arquivo?.takeIf { it.isFile } ?: video
                    val nome = "som-original.m4a"
                    val segundos = (fimDaCamada - ini).coerceIn(0.2, Regras.ANIMADA_MAX_SEGUNDOS)
                    val ok = runCatching {
                        Ffmpeg.executar(contexto, EdicaoDoSom.comandoDoAudioDoTrecho(bruto.absolutePath,
                            File(temporaria, nome).absolutePath, ini - atual.desde, segundos), segundos)
                    }.isSuccess && File(temporaria, nome).length() > 0
                    if (!ok) return@let null
                    return@let atual.copy(arquivoOriginal = nome, desde = 0.0, duracao = segundos)
                }
                val bruto = brutoDoSom?.arquivo ?: return@let null
                // Só o editor usa o original. O Opus já foi gravado no pacote.
                val nome = "som-original.${bruto.extension.lowercase().ifBlank { "m4a" }}"
                withContext(Dispatchers.IO) { bruto.copyTo(File(temporaria, nome), overwrite = true) }
                atual.copy(arquivoOriginal = nome)
            },
        )
        withContext(Dispatchers.IO) {
            Projetos.gravar(temporaria, projeto)
            destino.deleteRecursively()
            check(temporaria.renameTo(destino)) { "Não deu para guardar o projeto da figurinha." }
        }
    }

    // ---- Pacotes ----

    fun adicionarAoWhatsApp(pacote: PacoteDeFigurinhas, whatsapp: String, abrir: (android.content.Intent) -> Unit) {
        trabalho = viewModelScope.launch {
            ocupado = "Preparando o pacote para o WhatsApp…"
            try {
                val atualizado = withContext(Dispatchers.IO) {
                    pacotes.prepararParaWhatsApp(pacotes.ler(pacote.id) ?: throw ErroDeConversao("O pacote não existe mais."))
                }
                WhatsApp.avisarMudanca(contexto)
                recarregar()
                abrir(WhatsApp.intencaoDeAdicionar(contexto, whatsapp, atualizado))
            } catch (erro: Exception) {
                aviso = "Não deu para adicionar o pacote: ${erro.message}"
            } finally {
                ocupado = null
            }
        }
    }

    /**
     * Uma figurinha avulsa: tenta o SEND_STICKER do WhatsApp (não documentado). Se o
     * WhatsApp instalado não o tiver, adiciona o pacote completado com cópias.
     */
    fun enviarUmaAoWhatsApp(pacote: PacoteDeFigurinhas, figurinha: Figurinha, whatsapp: String, abrir: (android.content.Intent) -> Unit) {
        trabalho = viewModelScope.launch {
            ocupado = "Preparando a figurinha para o WhatsApp…"
            try {
                val atualizado = withContext(Dispatchers.IO) {
                    pacotes.prepararParaWhatsApp(pacotes.ler(pacote.id) ?: throw ErroDeConversao("O pacote não existe mais."))
                }
                WhatsApp.avisarMudanca(contexto)
                recarregar()
                val avulsa = WhatsApp.intencaoDeEnviarUma(contexto, whatsapp, atualizado, figurinha)
                abrir(if (!atualizado.temSom && WhatsApp.aceitaUma(contexto, whatsapp)) avulsa else WhatsApp.intencaoDeAdicionar(contexto, whatsapp, atualizado))
            } catch (erro: android.content.ActivityNotFoundException) {
                adicionarAoWhatsApp(pacote, whatsapp, abrir)
            } catch (erro: Exception) {
                aviso = "Não deu para mandar a figurinha: ${erro.message}"
            } finally {
                ocupado = null
            }
        }
    }

    fun renomear(pacote: PacoteDeFigurinhas, nome: String) {
        pacoteAberto = pacotes.renomear(pacote, nome)
        WhatsApp.avisarMudanca(contexto)
        recarregar()
    }

    fun remover(pacote: PacoteDeFigurinhas, figurinha: Figurinha) {
        pacoteAberto = pacotes.remover(pacote, figurinha)
        WhatsApp.avisarMudanca(contexto)
        recarregar()
    }

    fun excluir(pacote: PacoteDeFigurinhas) {
        pacotes.excluir(pacote)
        pacoteAberto = null
        WhatsApp.avisarMudanca(contexto)
        recarregar()
    }

    override fun onCleared() {
        DublagensDosEstudios.desligar("figurinhas", dublagens)
        pararSomDaPrevia()
        removerSom()
        previaFinal?.let { it.arquivo.delete(); it.som?.delete() }
        origem?.copia?.delete()
        camadas.forEach { it.origem?.copia?.delete() }
        trechos.keys.toList().forEach(::esquecerTrecho)
    }

    private companion object {
        const val CONVERTENDO_PARA_A_PREVIA = "Convertendo o trecho para uma versão leve…"
    }
}
