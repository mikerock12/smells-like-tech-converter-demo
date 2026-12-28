package br.com.smellsliketech.converter.conversao

import br.com.smellsliketech.converter.traduz
import br.com.smellsliketech.converter.traduzNumerada
import android.content.Context
import android.annotation.SuppressLint
import android.content.Intent
import android.content.ClipData
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Estado compartilhado pela tela e pelo serviço, não pelo ciclo de vida de um ViewModel. */
class Trabalho(val id: String, val titulo: String, val arquivos: List<String>) {
    var progresso by mutableStateOf(0)
    var restante by mutableStateOf<Int?>(null)
    var etapa by mutableStateOf("Na fila…")
    internal var andamento = Andamento()
    /** Num lote: quantos arquivos já passaram, e os que falharam, com o motivo. */
    var feitos by mutableStateOf(0)
    var falhas by mutableStateOf<List<Pair<String, String>>>(emptyList())
    var resultados by mutableStateOf<List<Resultado>>(emptyList())
    var transcricoes by mutableStateOf<List<Transcricao>>(emptyList())
    var salvando by mutableStateOf(false)
    var erro by mutableStateOf<String?>(null)
    var terminado by mutableStateOf(false)
    /** Um arquivo por vez: a etapa mostra em qual deles está. */
    internal var lote = false
    fun textoDaEtapa(): String = if (lote && etapa == "Preparando…") traduz("Arquivo {0} de {1}", (feitos + 1).coerceAtMost(arquivos.size), arquivos.size) else traduzNumerada(etapa)
    internal var tarefa: Job? = null
    internal var midia = false
    /** Trabalho de fora da fila (separação, exportação do estúdio): como cancelá-lo pela notificação. */
    internal var aoCancelar: (() -> Unit)? = null
    /** Tela que o toque na notificação abre; sem ela, a tela inicial do Converter. */
    internal var abrir: Intent? = null
    /** Trabalho demorado: com o app fora da frente, uma notificação diz que terminou ou por que parou. */
    internal var avisarNoFim = false
}

class FilaDeConversoes private constructor(private val contexto: Context) {
    val trabalhos = mutableStateListOf<Trabalho>()
    /**
     * Trabalhos longos que rodam fora da fila (separar faixas, exportar música ou vídeo do
     * estúdio), mas que também precisam continuar com a tela apagada ou em outro app: o
     * serviço em primeiro plano os mostra na notificação, com porcentagem e tempo.
     */
    val externos = mutableStateListOf<Trabalho>()
    private val pendentes = linkedMapOf<Trabalho, suspend () -> List<Resultado>>()
    private val vez = Mutex() // Não duplicar o modelo/RAM/CPU de narrações longas.
    internal var escopo: CoroutineScope? = null
    internal var aoMudar: (() -> Unit)? = null

    fun enfileirar(trabalho: Trabalho, midia: Boolean = true, uris: List<Uri> = emptyList(), fazer: suspend () -> List<Resultado>) {
        trabalho.midia = midia
        trabalhos.add(0, trabalho)
        pendentes[trabalho] = fazer
        try {
            // Ação do usuário com Activity visível. Notificar antes de copiar/OCR/carregar.
            val pedido = Intent(contexto, ServicoDeConversao::class.java)
            pedido.comLeitura(uris)
            ContextCompat.startForegroundService(contexto, pedido)
        } catch (erro: Exception) {
            pendentes.remove(trabalho)
            terminar(trabalho, "Não foi possível iniciar a conversão em segundo plano: ${erro.message}")
        }
    }

    private fun Intent.comLeitura(uris: List<Uri>): Intent {
        val documentos = uris.filter { it.scheme == "content" }
        if (documentos.isEmpty()) return this
        clipData = ClipData.newRawUri("Arquivos da conversão", documentos.first()).apply {
            documentos.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        return addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    internal fun iniciarPendentes(escopoDoServico: CoroutineScope) {
        escopo = escopoDoServico
        val pedidos = pendentes.toMap()
        pendentes.clear()
        for ((trabalho, fazer) in pedidos) {
            trabalho.tarefa = escopoDoServico.launch {
                try {
                    vez.withLock {
                        trabalho.etapa = "Preparando…"
                        trabalho.andamento = Andamento()
                        aoMudar?.invoke()
                        trabalho.resultados = fazer()
                    }
                    trabalho.progresso = 100
                } catch (erro: CancellationException) {
                    trabalho.erro = trabalho.erro ?: "Cancelada."
                } catch (erro: SecurityException) {
                    trabalho.erro = "O Android não deu acesso ao arquivo. Compartilhe de novo, ou escolha-o em Escolher arquivos."
                } catch (erro: OutOfMemoryError) {
                    trabalho.erro = "O arquivo é grande demais para a memória deste celular."
                } catch (erro: Exception) {
                    trabalho.erro = erro.message ?: "A conversão falhou."
                } finally {
                    terminar(trabalho, trabalho.erro)
                }
            }
        }
    }

    private fun terminar(trabalho: Trabalho, erro: String?) {
        if (trabalho.avisarNoFim && erro != "Cancelada.") AvisoDeConclusao.mostrar(contexto, trabalho.titulo, erro ?: trabalho.arquivos.take(3).joinToString(), erro == null, trabalho.abrir)
        trabalho.erro = erro
        trabalho.restante = null
        trabalho.terminado = true
        trabalho.tarefa = null
        RecuperacaoDeTrabalho.obter(contexto).concluir(trabalho.id)
        aoMudar?.invoke()
    }

    internal fun ativos(): List<Trabalho> = trabalhos.filterNot { it.terminado } + externos.filterNot { it.terminado }

    fun ativosAtuais(): List<Trabalho> = ativos()

    fun cancelarTodos(mensagem: String = "Cancelada.") = interromper(mensagem)

    /**
     * Começa a acompanhar um trabalho externo; o serviço sobe e segura a CPU até [concluirExterno].
     * [uris] vieram de outro app: o serviço guarda a permissão de leitura mesmo se a tela que as recebeu fechar.
     */
    fun acompanhar(
        titulo: String, midia: Boolean = true, destinoTela: String = RecuperacaoDeTrabalho.inferirDestinoTela(titulo),
        uris: List<Uri> = emptyList(), abrir: Intent? = null, aoCancelar: () -> Unit,
    ): Trabalho {
        val trabalho = Trabalho(java.util.UUID.randomUUID().toString(), titulo, emptyList())
        trabalho.midia = midia
        trabalho.aoCancelar = aoCancelar
        trabalho.abrir = abrir
        trabalho.etapa = "Preparando…"
        externos.add(trabalho)
        RecuperacaoDeTrabalho.obter(contexto).registrarOperacao(
            id = trabalho.id,
            tipo = RecuperacaoDeTrabalho.TIPO_EXTERNO,
            titulo = titulo,
            destinoTela = destinoTela,
        )
        try {
            // Com o serviço de pé (outra etapa acabou de terminar), basta avisar: pedir um início
            // novo com o app em outra tela é recusado pelo Android 12+.
            val pedido = Intent(contexto, ServicoDeConversao::class.java)
            val comLeitura = uris.any { it.scheme == "content" } && try {
                ContextCompat.startForegroundService(contexto, Intent(pedido).comLeitura(uris))
                abrir?.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                true
            } catch (_: SecurityException) { false } // O outro app não deixa repassar a permissão: segue sem ela.
            if (!comLeitura && (!ServicoDeConversao.vivo || aoMudar == null)) ContextCompat.startForegroundService(contexto, pedido)
        } catch (erro: Exception) {
            // Sem o serviço o trabalho continua com o app aberto; só não sobrevive à tela apagada.
            android.util.Log.w("FilaDeConversoes", "Serviço em primeiro plano recusado: ${erro.message}")
        }
        aoMudar?.invoke()
        return trabalho
    }

    /** Atualiza etapa e porcentagem (0–100) de um trabalho externo; a estimativa recomeça quando a etapa volta a zero.
     *  Quem já calcula o próprio tempo passa [restante] com [estimar] falso. */
    fun atualizarExterno(trabalho: Trabalho, etapa: String, porcentagem: Int, restante: Int? = null, estimar: Boolean = true) {
        if (trabalho.terminado) return
        val p = porcentagem.coerceIn(0, 99)
        if (p + 1 < trabalho.progresso) trabalho.andamento = Andamento()
        trabalho.etapa = etapa
        trabalho.progresso = p
        trabalho.restante = if (estimar) trabalho.andamento.registrar(p) else restante
        RecuperacaoDeTrabalho.obter(contexto).atualizarProgresso(trabalho.id, p, etapa)
        aoMudar?.invoke()
    }

    fun concluirExterno(trabalho: Trabalho, erro: String? = null) {
        if (trabalho.terminado) return
        if (trabalho.avisarNoFim && erro != "Cancelada.") AvisoDeConclusao.mostrar(contexto, trabalho.titulo, erro ?: "Concluído", erro == null, trabalho.abrir)
        trabalho.erro = erro
        trabalho.restante = null
        trabalho.terminado = true
        externos.remove(trabalho)
        RecuperacaoDeTrabalho.obter(contexto).concluir(trabalho.id)
        aoMudar?.invoke()
    }

    fun cancelar(trabalho: Trabalho) {
        if (pendentes.remove(trabalho) != null) terminar(trabalho, "Cancelada.")
        else trabalho.tarefa?.cancel()
    }

    internal fun interromper(mensagem: String) {
        android.util.Log.w("FilaDeConversoes", mensagem)
        trabalhos.filterNot { it.terminado }.forEach {
            it.erro = mensagem
            cancelar(it)
        }
        externos.toList().forEach { it.aoCancelar?.invoke() }
    }

    fun avancar(trabalho: Trabalho, parcial: Int, estimar: Boolean = true) {
        escopo?.launch(Dispatchers.Main.immediate) {
            if (trabalho.terminado) return@launch
            trabalho.progresso = maxOf(trabalho.progresso, parcial.coerceIn(0, 99))
            if (estimar) trabalho.restante = trabalho.andamento.registrar(trabalho.progresso)
            RecuperacaoDeTrabalho.obter(contexto).atualizarProgresso(trabalho.id, trabalho.progresso, trabalho.etapa)
            aoMudar?.invoke()
        }
    }

    /** Um arquivo do lote terminou: o resultado já aparece, e a recuperação não o refaz. */
    fun terminouArquivo(trabalho: Trabalho, entrada: Entrada, resultados: List<Resultado>, falha: String?) {
        escopo?.launch(Dispatchers.Main.immediate) {
            if (trabalho.terminado) return@launch
            trabalho.feitos++
            if (falha != null) trabalho.falhas += entrada.nome to falha else trabalho.resultados += resultados
            RecuperacaoDeTrabalho.obter(contexto).marcarFeitos(trabalho.id, trabalho.feitos)
            aoMudar?.invoke()
        }
    }

    fun estimar(trabalho: Trabalho, restante: Int?, etapa: String? = null) {
        escopo?.launch(Dispatchers.Main.immediate) {
            if (trabalho.terminado) return@launch
            trabalho.restante = restante // Null apaga a estimativa da etapa anterior.
            etapa?.let { trabalho.etapa = it }
            RecuperacaoDeTrabalho.obter(contexto).atualizarProgresso(trabalho.id, trabalho.progresso, trabalho.etapa)
            aoMudar?.invoke()
        }
    }

    companion object {
        // Guarda exclusivamente applicationContext, nunca uma Activity/Service.
        @SuppressLint("StaticFieldLeak")
        @Volatile private var instancia: FilaDeConversoes? = null
        fun obter(contexto: Context): FilaDeConversoes = instancia ?: synchronized(this) {
            instancia ?: FilaDeConversoes(contexto.applicationContext).also { instancia = it }
        }
    }
}
