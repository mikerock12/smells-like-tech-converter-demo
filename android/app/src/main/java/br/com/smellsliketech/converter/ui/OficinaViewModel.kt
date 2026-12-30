package br.com.smellsliketech.converter.ui

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import br.com.smellsliketech.converter.cloudsync.AndroidCloudSyncStore
import br.com.smellsliketech.converter.cloudsync.ServicoDeCloudSync
import br.com.smellsliketech.converter.conversao.EntradaRecuperavel
import br.com.smellsliketech.converter.conversao.FilaDeConversoes
import br.com.smellsliketech.converter.conversao.OpcoesJson
import br.com.smellsliketech.converter.conversao.RecuperacaoDeTrabalho
import br.com.smellsliketech.converter.conversao.RegistroRecuperavel
import br.com.smellsliketech.converter.conversao.Trabalho
import br.com.smellsliketech.converter.conversao.Entrada
import br.com.smellsliketech.converter.conversao.Midia
import br.com.smellsliketech.converter.conversao.Ferramenta
import br.com.smellsliketech.converter.conversao.ModeloWhisper
import br.com.smellsliketech.converter.conversao.ModelosWhisper
import br.com.smellsliketech.converter.conversao.Motor
import br.com.smellsliketech.converter.conversao.Narracao
import br.com.smellsliketech.converter.conversao.PastaEscolhida
import br.com.smellsliketech.converter.conversao.Opcoes
import br.com.smellsliketech.converter.conversao.Resultado
import br.com.smellsliketech.converter.conversao.Tipo
import br.com.smellsliketech.converter.conversao.Transcricao
import br.com.smellsliketech.converter.licenca.Acesso
import br.com.smellsliketech.converter.licenca.SincronizacaoDaLicenca
import br.com.smellsliketech.converter.loja.Loja
import br.com.smellsliketech.converter.loja.novaLoja
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.UUID

class OficinaViewModel(aplicacao: Application) : AndroidViewModel(aplicacao) {
    private val contexto get() = getApplication<Application>()
    private val acesso = Acesso(aplicacao)
    private val fila = FilaDeConversoes.obter(aplicacao)

    var situacao by mutableStateOf(acesso.situacao())
        private set

    /** O preço que a loja mostra (só a Google Play sabe) e o último recado dela. */
    var precoDaLoja by mutableStateOf<String?>(null)
        private set
    var emailDaConta by mutableStateOf<String?>(null)
        private set
    var ocupada by mutableStateOf(false)
        private set
    private val conta = br.com.smellsliketech.converter.loja.ContaUnificada(aplicacao) { recarregarConta() }
    private fun recarregarConta() {
        emailDaConta = conta.email
        atualizarSituacao()
    }
    fun sairDaConta() = conta.sair()
    fun entrarNaConta(email: String, codigo: String?) {
        if (ocupada) return
        ocupada = true
        viewModelScope.launch {
            try {
                conta.entrar(email, codigo)
                recadoDaLoja = if (codigo == null) "Confira seu e-mail." else null
                if (codigo != null) loja.sincronizar()
            } catch (_: Exception) {
                recadoDaLoja = "Confira o e-mail, o código e a conexão."
            } finally { ocupada = false }
        }
    }
    var precoAnualDaLoja by mutableStateOf<String?>(null)
        private set
    fun comprarAnual(atividade: Activity) = loja.comprarAnual(atividade)
    var precoMensalDaLoja by mutableStateOf<String?>(null)
        private set
    var recadoDaLoja by mutableStateOf<String?>(null)

    private val loja = novaLoja(aplicacao, object : Loja.Ouvinte {
        override fun comprou(json: String, assinatura: String): Boolean {
            val jaTinha = situacao is Acesso.Situacao.Comprada || situacao is Acesso.Situacao.Assinada
            val recibo = acesso.guardarCompra(json, assinatura)
            atualizarSituacao()
            if (recibo == null) {
                recadoDaLoja = "A Google Play mandou um recibo que não confere. A compra não foi liberada; fale com converter@smellsliketech.com.br."
                return false
            }
            if (!jaTinha) recadoDaLoja = if (recibo.mensal)
                "Assinatura confirmada. O app está liberado enquanto ela estiver ativa; cancele quando quiser na Google Play."
            else "Compra confirmada. O app está liberado para sempre, também nos outros celulares com a mesma conta Google."
            return true
        }

        override fun pendente() {
            recadoDaLoja = "O pagamento ainda não caiu. O app libera sozinho quando a Google Play confirmar."
        }

        override fun semCompra() {
            if (situacao is Acesso.Situacao.Comprada) {
                acesso.esquecerCompra()
                atualizarSituacao()
            }
        }

        override fun semAssinatura() {
            acesso.esquecerAssinatura()
            atualizarSituacao()
        }

        override fun falhou(mensagem: String) {
            recadoDaLoja = mensagem
        }
    })

    init {
        emailDaConta = conta.email
        conta.acompanhar()
        viewModelScope.launch {
            loja.sincronizar()
            precoAnualDaLoja = loja.precoAnual()
            precoDaLoja = loja.preco()
            precoMensalDaLoja = loja.precoMensal()
        }
    }

    fun comprar(atividade: Activity, mensal: Boolean = false) {
        recadoDaLoja = null
        loja.comprar(atividade, mensal)
    }

    /** "Restaurar compra": pergunta de novo à loja, por exemplo depois de trocar de celular. */
    fun restaurar() {
        viewModelScope.launch {
            loja.sincronizar()
            if (situacao !is Acesso.Situacao.Comprada && situacao !is Acesso.Situacao.Assinada && situacao !is Acesso.Situacao.Unificada && recadoDaLoja == null) {
                recadoDaLoja = "A Google Play não achou a compra nesta conta. Confira se a Play Store está com a conta usada na compra."
            }
        }
    }

    override fun onCleared() {
        conta.encerrar()
        loja.encerrar()
    }
    val entradas = mutableStateListOf<Entrada>()
    val trabalhos = fila.trabalhos
    val ferramentaDoTipo = mutableStateMapOf<Tipo, Ferramenta>()
    val opcoesDaFerramenta = mutableStateMapOf<Ferramenta, Opcoes>()
    var aviso by mutableStateOf<String?>(null)
    var mostrarLicenca by mutableStateOf(false)
    var mostrarModelos by mutableStateOf(false)
    var mostrarFigurinhas by mutableStateOf(false)
    var mostrarCloudSync by mutableStateOf(false)
    var cloudSyncTicket by mutableStateOf<String?>(null)
    var projetoDeVideoParaAbrir by mutableStateOf<String?>(null)
    var projetoDeImagemParaAbrir by mutableStateOf<String?>(null)
    var textoParaNarrar by mutableStateOf<String?>(null)
    var trabalhosRecuperaveis by mutableStateOf<List<RegistroRecuperavel>>(emptyList())
    private var recuperacaoVerificada = false

    /** As portas da tela inicial: o app abre nela, e arquivos recebidos vão direto à conversão. */
    enum class Tela { INICIO, CONVERTER, ESTUDIO, MUSICA, IMAGEM, PLAYER }
    var arquivoDoPlayer by mutableStateOf<android.net.Uri?>(null)
    var envioDoPlayer by mutableStateOf<br.com.smellsliketech.converter.player.EnvioDoPlayer?>(null)
    /** O envio veio do Player avulso: ao voltar do estúdio, o arquivo reabre nele. */
    var envioDoPlayerAvulso by mutableStateOf(false)
    var tela by mutableStateOf(Tela.INICIO)

    /** Veio de "Transcrever áudio ou vídeo": os arquivos escolhidos já entram na transcrição. */
    var transcreverAoReceber = false
    /** Veio de "Mesmo volume nas músicas": a pasta escolhida já abre com a ferramenta certa. */
    var igualarAoReceber = false
    var lendoPasta by mutableStateOf(false)
        private set
    var opcoesDaNarracao by mutableStateOf(Ferramenta.TEXTO_NARRAR.opcoesPadrao())

    /** Os modelos do Whisper no celular; a tela dos modelos atualiza enquanto está aberta. */
    val estadoDosModelos = mutableStateMapOf<ModeloWhisper, ModelosWhisper.Estado>()

    // Depois do mapa acima: um download que terminou com o app fechado é conferido ao abrir.
    init {
        viewModelScope.launch { atualizarModelos() }
        // Revogação e registro do celular com rede, sem atrasar nada (PAY-01, LIC-01).
        viewModelScope.launch(Dispatchers.IO) {
            SincronizacaoDaLicenca(acesso).sincronizar()
            launch(Dispatchers.Main) { atualizarSituacao() }
        }
    }

    /** Por que a chave guardada não liberou o app (revogada, limite de aparelhos), para a tela de licença. */
    val recusaDaChave: String? get() = acesso.recusaDaChaveGuardada()

    fun atualizarSituacao() {
        situacao = acesso.situacao()
        // Um modelo que terminou de baixar com o app em segundo plano é conferido e posto no lugar aqui.
        viewModelScope.launch { atualizarModelos() }
    }

    /**
     * `mimeDoRemetente`: o tipo que o app que compartilhou declarou. Vale quando o arquivo
     * chega sem nome nem tipo (alguns apps só mandam um content:// numerado).
     */
    fun adicionar(uris: List<Uri>, mimeDoRemetente: String? = null) {
        val recusados = mutableListOf<String>()
        for (uri in uris) {
            val mime = runCatching { contexto.contentResolver.getType(uri) }.getOrNull()
                ?: mimeDoRemetente?.takeUnless { it.endsWith("/*") || it == "application/octet-stream" }
            val (nomeInformado, bytes) = descrever(uri)
            // Sem extensão, o nome ganha a do tipo: é por ela que o app reconhece documentos.
            val nome = if ('.' in nomeInformado || mime == null) nomeInformado
            else MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.let { "$nomeInformado.$it" } ?: nomeInformado
            val tipo = Tipo.de(mime, nome)
            if (tipo == null) recusados += nome else if (entradas.none { it.uri == uri }) entradas += Entrada(uri, nome, tipo, bytes)
        }
        if (transcreverAoReceber) {
            ferramentaDoTipo[Tipo.AUDIO] = Ferramenta.AUDIO_TRANSCREVER
            ferramentaDoTipo[Tipo.VIDEO] = Ferramenta.VIDEO_TRANSCREVER
            transcreverAoReceber = false
        }
        if (uris.isNotEmpty()) tela = Tela.CONVERTER
        aviso = when (recusados.size) {
            0 -> null
            1 -> "“${recusados.first()}” não é de um tipo que o app converte."
            else -> "${recusados.size} arquivos não são de um tipo que o app converte."
        }
    }

    /** Uma pasta inteira, com as subpastas: entra só o que o app converte. Nulo: a pessoa desistiu. */
    fun adicionarPasta(arvore: Uri?) {
        val igualar = igualarAoReceber
        igualarAoReceber = false
        if (arvore == null) return
        tela = Tela.CONVERTER
        aviso = null
        lendoPasta = true
        // A permissão vale para a árvore toda e continua depois de fechar o app: o lote pode ser retomado.
        runCatching { contexto.contentResolver.takePersistableUriPermission(arvore, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        viewModelScope.launch {
            try {
                val achados = PastaEscolhida.ler(contexto, arvore, soAudio = igualar)
                val jaEstao = entradas.mapTo(HashSet()) { it.uri }
                entradas.addAll(achados.filter { it.uri !in jaEstao })
                if (igualar) ferramentaDoTipo[Tipo.AUDIO] = Ferramenta.AUDIO_MESMO_VOLUME
                if (achados.isEmpty()) aviso = if (igualar) "Nenhuma música foi encontrada nesta pasta." else "Nenhum arquivo aceito foi encontrado nesta pasta."
            } catch (erro: kotlinx.coroutines.CancellationException) {
                throw erro
            } catch (_: Exception) {
                aviso = "Não foi possível ler esta pasta. Escolha outra, ou use Escolher arquivos."
            } finally {
                lendoPasta = false
            }
        }
    }

    fun removerTodos(tipo: Tipo) {
        entradas.removeAll { it.tipo == tipo }
    }

    private fun descrever(uri: Uri): Pair<String, Long> {
        runCatching {
            contexto.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nome = cursor.getString(0) ?: uri.lastPathSegment ?: "arquivo"
                    val bytes = if (cursor.isNull(1)) 0L else cursor.getLong(1)
                    return nome to bytes
                }
            }
        }
        return (uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "arquivo") to 0L
    }

    fun remover(entrada: Entrada) {
        entradas.remove(entrada)
    }

    /** Recebe mídia encaminhada do SLT Player com eventual recorte A/B inicial (sem alterar o original). */
    fun adicionarDoPlayer(uri: Uri, intervalo: br.com.smellsliketech.converter.player.IntervaloDoPlayer? = null) {
        val lease = br.com.smellsliketech.converter.player.CoordenadorDeHandoff.consumir("converter")
        val recorte = lease?.intervalo ?: intervalo
        adicionar(listOf(uri))
        val entrada = entradas.lastOrNull { it.uri == uri } ?: return
        if (recorte != null && recorte.valido) {
            val inicio = recorte.inicioUs / 1_000_000.0
            val fim = recorte.fimUs / 1_000_000.0
            when (entrada.tipo) {
                Tipo.VIDEO -> {
                    ferramentaDoTipo[Tipo.VIDEO] = Ferramenta.VIDEO_CORTAR
                    opcoesDaFerramenta[Ferramenta.VIDEO_CORTAR] = Ferramenta.VIDEO_CORTAR.opcoesPadrao().copy(
                        inicioSegundos = inicio,
                        fimSegundos = fim,
                    )
                }
                Tipo.AUDIO -> {
                    ferramentaDoTipo[Tipo.AUDIO] = Ferramenta.AUDIO_CORTAR
                    opcoesDaFerramenta[Ferramenta.AUDIO_CORTAR] = Ferramenta.AUDIO_CORTAR.opcoesPadrao().copy(
                        inicioSegundos = inicio,
                        fimSegundos = fim,
                    )
                }
                else -> Unit
            }
        }
    }

    /** O botão Dublar do Player: o vídeo ou o áudio entra na lista com a dublagem escolhida. */
    fun adicionarParaDublar(uri: Uri) {
        br.com.smellsliketech.converter.player.CoordenadorDeHandoff.consumir("converter")
        adicionar(listOf(uri))
        when (entradas.lastOrNull { it.uri == uri }?.tipo) {
            Tipo.VIDEO -> ferramentaDoTipo[Tipo.VIDEO] = Ferramenta.VIDEO_DUBLAR
            Tipo.AUDIO -> ferramentaDoTipo[Tipo.AUDIO] = Ferramenta.AUDIO_DUBLAR
            else -> Unit
        }
    }

    /** Devolve uma exportação à fila do SLT Player sem substituir o arquivo original. */
    fun retornarExportacaoAoPlayer(uri: Uri, nome: String) {
        br.com.smellsliketech.converter.player.CoordenadorDeHandoff.oferecerRetornoAoPlayer(uri, nome)
        arquivoDoPlayer = uri
        tela = Tela.PLAYER
    }

    fun ferramentaDe(tipo: Tipo): Ferramenta {
        val disponiveis = Ferramenta.para(tipo, entradas.filter { it.tipo == tipo }.map { it.extensao })
        return ferramentaDoTipo[tipo]?.takeIf { it in disponiveis } ?: disponiveis.first()
    }

    /** As escolhas de cada ferramenta ficam guardadas enquanto o app está aberto. */
    fun opcoesDe(ferramenta: Ferramenta): Opcoes = opcoesDaFerramenta[ferramenta] ?: ferramenta.opcoesPadrao().let { padrao ->
        // A transcrição abre com o melhor modelo que já está no celular.
        if (!ferramenta.transcreve) padrao
        else padrao.copy(modelo = modelosInstalados().let { instalados -> instalados.firstOrNull { it.id == padrao.modelo } ?: instalados.lastOrNull() }?.id ?: padrao.modelo)
    }

    fun modelosInstalados(): List<ModeloWhisper> = ModeloWhisper.entries.filter { ModelosWhisper.instalado(contexto, it) }

    suspend fun atualizarModelos() {
        for (modelo in ModeloWhisper.entries) estadoDosModelos[modelo] = ModelosWhisper.estado(contexto, modelo)
    }

    fun baixarModelo(modelo: ModeloWhisper) {
        runCatching { ModelosWhisper.baixar(contexto, modelo) }
            .onFailure { estadoDosModelos[modelo] = ModelosWhisper.Estado.Falhou("O Android não deixou baixar: ${it.message}") }
        viewModelScope.launch { atualizarModelos() }
    }

    fun cancelarModelo(modelo: ModeloWhisper) {
        ModelosWhisper.cancelar(contexto, modelo)
        viewModelScope.launch { atualizarModelos() }
    }

    fun apagarModelo(modelo: ModeloWhisper) {
        ModelosWhisper.apagar(contexto, modelo)
        opcoesDaFerramenta.keys.filter { it.transcreve }.forEach { opcoesDaFerramenta.remove(it) }
        viewModelScope.launch { atualizarModelos() }
    }

    fun cancelar(trabalho: Trabalho) {
        fila.cancelar(trabalho)
    }

    /** Converte todos os arquivos de um tipo com a ferramenta escolhida para ele. */
    fun converter(tipo: Tipo) {
        atualizarSituacao()
        if (!situacao.podeConverter) {
            mostrarLicenca = true
            return
        }
        val grupo = entradas.filter { it.tipo == tipo }
        if (grupo.isEmpty()) return
        val ferramenta = ferramentaDe(tipo)
        val opcoes = opcoesDe(ferramenta)
        if (ferramenta.transcreve && modelosInstalados().none { it.id == opcoes.modelo }) {
            aviso = "Para transcrever, baixe um modelo do Whisper primeiro (uma vez só; depois funciona sem internet)."
            mostrarModelos = true
            return
        }
        entradas.removeAll { it.tipo == tipo }
        enfileirarConversao(ferramenta, grupo, opcoes)
    }

    private fun enfileirarConversao(ferramenta: Ferramenta, grupo: List<Entrada>, opcoes: Opcoes) {
        // Os de uma pasta já têm a permissão da árvore, guardada quando ela foi escolhida.
        val avulsos = grupo.filter { it.pasta.isEmpty() }
        avulsos.forEach { entrada ->
            runCatching {
                contexto.contentResolver.takePersistableUriPermission(
                    entrada.uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
        val trabalho = Trabalho(UUID.randomUUID().toString(), ferramenta.titulo, grupo.map { it.nome })
        trabalho.lote = grupo.size > 1 && !ferramenta.juntaTudo
        trabalho.avisarNoFim = ferramenta.dubla || grupo.size > avulsos.size
        RecuperacaoDeTrabalho.obter(contexto).registrarConversao(
            id = trabalho.id,
            ferramenta = ferramenta,
            opcoes = opcoes,
            entradas = grupo.map { EntradaRecuperavel(it.uri.toString(), it.nome, it.tipo.name, it.bytes, it.pasta, it.dentro) },
        )
        if (ferramenta.transcreve) {
            fila.enfileirar(trabalho, uris = avulsos.map { it.uri }) {
                trabalho.transcricoes = Motor.transcrever(
                    contexto, grupo, opcoes,
                    aoAvancar = { parcial -> avancar(trabalho, parcial, estimar = grupo.size > 1) },
                    aoEstimar = { restante -> fila.estimar(trabalho, restante, "Transcrevendo…") },
                )
                emptyList()
            }
            return
        }
        fila.enfileirar(trabalho, midia = ferramenta.narra || ferramenta.tipo in setOf(Tipo.AUDIO, Tipo.VIDEO, Tipo.IMAGEM), uris = avulsos.map { it.uri }) {
            Motor.executar(contexto, ferramenta, grupo, opcoes,
                aoEstimarNarracao = { restante, etapa -> fila.estimar(trabalho, restante, etapa) },
                aoTerminarArquivo = { entrada, resultados, falha -> fila.terminouArquivo(trabalho, entrada, resultados, falha) },
            ) { parcial -> avancar(trabalho, parcial, estimar = !ferramenta.estimaSozinha) }
        }
    }

    /** A porcentagem e, a partir dela, o tempo que falta (quem sabe estimar melhor manda em aoEstimar). */
    private fun avancar(trabalho: Trabalho, parcial: Int, estimar: Boolean = true) {
        fila.avancar(trabalho, parcial, estimar)
    }

    /** Salva uma transcrição no formato escolhido; o arquivo aparece na lista do trabalho. */
    fun salvarTranscricao(trabalho: Trabalho, transcricao: Transcricao, formato: String) {
        if (trabalho.salvando) return
        trabalho.salvando = true
        viewModelScope.launch {
            try {
                val resultado = Midia.salvar(contexto, transcricao, formato)
                trabalho.resultados = trabalho.resultados.filterNot { it.nome == resultado.nome } + resultado
            } catch (erro: Exception) {
                aviso = erro.message ?: "Não deu para salvar a transcrição."
            } finally {
                trabalho.salvando = false
            }
        }
    }

    /** O arquivo leva as primeiras palavras do texto: "bom-dia-este-texto-vira-narracao.mp3". */
    private fun nomeDaNarracao(texto: String): String =
        Normalizer.normalize(texto.trim().split(Regex("\\s+")).take(5).joinToString("-"), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}"), "")
            .replace(Regex("[^A-Za-z0-9-]"), "")
            .lowercase()
            .trim('-')
            .take(40)
            .ifBlank { "texto" }

    fun narrar(texto: String) {
        textoParaNarrar = null
        atualizarSituacao()
        if (!situacao.podeConverter) {
            mostrarLicenca = true
            return
        }
        val trabalho = Trabalho(UUID.randomUUID().toString(), "Narração", listOf(texto.take(60) + if (texto.length > 60) "…" else ""))
        val opcoes = opcoesDaNarracao
        RecuperacaoDeTrabalho.obter(contexto).registrarNarracao(trabalho.id, texto, opcoes)
        fila.enfileirar(trabalho) {
            listOf(
                Narracao.narrar(contexto, texto, nomeDaNarracao(texto), opcoes,
                    aoEstimar = { restante, etapa -> fila.estimar(trabalho, restante, etapa) },
                ) { parcial -> avancar(trabalho, parcial, estimar = false) },
            )
        }
    }

    fun verificarRecuperacaoPendente() {
        if (recuperacaoVerificada) return
        recuperacaoVerificada = true
        val vivos = buildSet {
            fila.ativosAtuais().forEach { add(it.id) }
            if (AndroidCloudSyncStore.isSyncActive()) {
                add("cloud-sync")
                add("cloud-backup")
            }
        }
        val diario = RecuperacaoDeTrabalho.obter(contexto)
        val pendentes = diario.pendentes(vivos)
        // Sincronização e backup do SLT Cloud não perguntam nada: são idempotentes e retomam
        // sozinhos em segundo plano. Antes, fechar o app no meio da sincronização automática
        // (o sistema encerra o processo) fazia a próxima abertura dizer "fechado inesperadamente".
        val nuvem = pendentes.filter { it.tipo == RecuperacaoDeTrabalho.TIPO_CLOUD_SYNC || it.tipo == RecuperacaoDeTrabalho.TIPO_CLOUD_BACKUP }
        for (registro in nuvem) diario.concluir(registro.id)
        when {
            nuvem.any { it.tipo == RecuperacaoDeTrabalho.TIPO_CLOUD_BACKUP } -> runCatching { ServicoDeCloudSync.iniciarBackup(contexto, automatico = true) }
            nuvem.isNotEmpty() -> runCatching { ServicoDeCloudSync.iniciarSincronizacao(contexto, automatico = true) }
        }
        val restantes = pendentes - nuvem.toSet()
        if (restantes.isNotEmpty()) {
            trabalhosRecuperaveis = restantes
        }
    }

    fun descartarRecuperaveis() {
        trabalhosRecuperaveis = emptyList()
        RecuperacaoDeTrabalho.obter(contexto).limparTodos()
    }

    fun retomarRecuperaveis(registros: List<RegistroRecuperavel>) {
        trabalhosRecuperaveis = emptyList()
        RecuperacaoDeTrabalho.obter(contexto).limparTodos()
        atualizarSituacao()

        var retomouConversao = false
        var retomouCloud = false
        var destinoExterno: String? = null
        val avisos = mutableListOf<String>()

        for (registro in registros) {
            when (registro.tipo) {
                RecuperacaoDeTrabalho.TIPO_CLOUD_BACKUP -> {
                    ServicoDeCloudSync.iniciarBackup(contexto)
                    retomouCloud = true
                }
                RecuperacaoDeTrabalho.TIPO_CLOUD_SYNC -> {
                    ServicoDeCloudSync.iniciarSincronizacao(contexto)
                    retomouCloud = true
                }
                RecuperacaoDeTrabalho.TIPO_NARRACAO -> {
                    val texto = registro.textoNarracao
                    if (!texto.isNullOrBlank()) {
                        registro.opcoesJson?.let { OpcoesJson.desserializar(it) }?.let { opcoesDaNarracao = it }
                        narrar(texto)
                        retomouConversao = true
                    }
                }
                RecuperacaoDeTrabalho.TIPO_CONVERSAO -> {
                    if (!situacao.podeConverter) {
                        mostrarLicenca = true
                        continue
                    }
                    val ferramenta = Ferramenta.entries.firstOrNull { it.name == registro.ferramenta }
                    val opcoes = registro.opcoesJson?.let { OpcoesJson.desserializar(it) } ?: ferramenta?.opcoesPadrao()
                    if (ferramenta == null || opcoes == null) {
                        avisos += "${registro.titulo}: não foi possível recuperar os parâmetros."
                        continue
                    }
                    // Numa pasta basta conferir um arquivo: a permissão é uma só, e podem ser milhares.
                    val pastaAcessivel = mutableMapOf<String, Boolean>()
                    val grupo = registro.entradas.drop(registro.feitos).mapNotNull { e ->
                        val tipo = Tipo.entries.firstOrNull { it.name == e.tipo } ?: return@mapNotNull null
                        val uri = Uri.parse(e.uri)
                        fun abre() = runCatching { contexto.contentResolver.openInputStream(uri)?.use { true } ?: false }.getOrDefault(false)
                        val acessivel = if (e.pasta.isEmpty()) abre() else pastaAcessivel.getOrPut(e.pasta, ::abre)
                        if (acessivel) Entrada(uri, e.nome, tipo, e.bytes, e.pasta, e.dentro) else null
                    }
                    if (grupo.isEmpty()) {
                        avisos += "${registro.titulo}: o Android revogou o acesso ao arquivo após fechar; selecione-o novamente em Escolher arquivos."
                        continue
                    }
                    enfileirarConversao(ferramenta, grupo, opcoes)
                    retomouConversao = true
                }
                RecuperacaoDeTrabalho.TIPO_EXTERNO -> {
                    destinoExterno = destinoExterno ?: registro.destinoTela
                }
            }
        }

        when {
            retomouConversao -> tela = Tela.CONVERTER
            retomouCloud -> mostrarCloudSync = true
            destinoExterno == "musica" -> tela = Tela.MUSICA
            destinoExterno == "estudio" -> tela = Tela.ESTUDIO
            destinoExterno == "imagem" -> tela = Tela.IMAGEM
            destinoExterno == "cloud" -> mostrarCloudSync = true
            destinoExterno == "player" -> tela = Tela.PLAYER
        }
        if (avisos.isNotEmpty()) {
            aviso = avisos.joinToString("\n")
        }
    }

    /**
     * Só as conversões perguntam antes de fechar. A sincronização e o backup do SLT Cloud seguem
     * no serviço em segundo plano depois que o app fecha, terminam e se encerram sozinhos.
     */
    fun temTrabalhoEmAndamento(): Boolean = fila.ativosAtuais().isNotEmpty()

    fun resumoTrabalhoEmAndamento(): String {
        val partes = mutableListOf<String>()
        val ativos = fila.ativosAtuais()
        if (ativos.size == 1) {
            partes += ativos.first().titulo
        } else if (ativos.size > 1) {
            partes += "${ativos.size} processos (${ativos.first().titulo})"
        }
        return partes.joinToString(" e ")
    }

    fun pausarTudoParaContinuarDepois() {
        RecuperacaoDeTrabalho.obter(contexto).marcarTodosPausadosParaRetomar()
        fila.cancelarTodos("Pausado para continuar depois.")
        if (AndroidCloudSyncStore.isSyncActive()) {
            ServicoDeCloudSync.cancelar(contexto)
        }
    }

    fun cancelarTudoELimpar() {
        fila.cancelarTodos("Cancelada.")
        if (AndroidCloudSyncStore.isSyncActive()) {
            ServicoDeCloudSync.cancelar(contexto)
        }
        RecuperacaoDeTrabalho.obter(contexto).limparTodos()
    }

    fun limparTerminados() {
        trabalhos.removeAll { it.terminado }
    }

    suspend fun ativar(chave: String): Acesso.Ativacao = withContext(Dispatchers.Default) { acesso.ativar(chave) }
        .also { atualizarSituacao() }

    fun removerLicenca() {
        acesso.remover()
        atualizarSituacao()
    }
}
