package br.com.smellsliketech.converter.dublagem

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import br.com.smellsliketech.converter.conversao.FilaDeConversoes
import br.com.smellsliketech.converter.conversao.Mimes
import br.com.smellsliketech.converter.conversao.Saida
import br.com.smellsliketech.converter.conversao.Trabalho
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A dublagem de um clipe do Estúdio de Vídeo ou do Estúdio Musical leva minutos e pertence ao processo,
 * não à tela: dá para continuar editando, trocar de app ou apagar a tela. Se o projeto não estiver mais
 * aberto no fim, o resultado vai para Downloads.
 */
internal object DublagensDosEstudios {
    /** O estúdio aberto. [receber] fica com o arquivo dublado e diz se o clipe [chave] ainda existe. */
    interface Estudio {
        suspend fun receber(chave: String, dublado: File, nome: String): Boolean
        /** Quem também usa o texto traduzido (a legenda da figurinha) recebe a dublagem inteira. */
        suspend fun receber(chave: String, pronta: Dublagem.Pronta, nome: String): Boolean = receber(chave, pronta.arquivo, nome)
        fun avisar(mensagem: String)
    }

    class Tarefa(val dono: String, val trabalho: Trabalho)

    private val escopo = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var tarefa: Job? = null
    var atual by mutableStateOf<Tarefa?>(null)
        private set

    private val abertos = mutableMapOf<String, Estudio>()

    fun ligar(dono: String, estudio: Estudio) { abertos[dono] = estudio }
    fun desligar(dono: String, estudio: Estudio) { if (abertos[dono] === estudio) abertos.remove(dono) }
    fun de(dono: String) = atual?.takeIf { it.dono == dono }?.trabalho

    /** [chave] identifica o clipe para quem pediu; [arquivo] é o som ou o vídeo dele. */
    fun iniciar(contexto: Context, dono: String, chave: String, arquivo: String, nome: String, opcoes: String, formato: String, pronto: String) {
        if (atual != null) return
        val app = contexto.applicationContext
        val fila = FilaDeConversoes.obter(app)
        val trabalho = fila.acompanhar("Dublagem do clipe") { cancelar() }
        trabalho.avisarNoFim = true
        atual = Tarefa(dono, trabalho)
        tarefa = escopo.launch {
            var erro: String? = null
            try {
                val escolhas = OpcoesDaDublagem.ler(opcoes, CatalogoDaDublagem.obter(app))
                val pronta = Dublagem(app) { etapa, porcentagem, restante ->
                    escopo.launch { fila.atualizarExterno(trabalho, etapa, porcentagem, restante, estimar = false) }
                }.criar(File(arquivo), Uri.fromFile(File(arquivo)), escolhas, formato)
                val saida = Saida.nomeDeSaida(nome, "dublado-${escolhas.idioma}", formato)
                if (abertos[dono]?.receber(chave, pronta, saida) == true) abertos[dono]?.avisar(pronto)
                else {
                    withContext(Dispatchers.IO) { Saida.gravarArquivo(app, saida, Mimes.de(formato), pronta.arquivo) }
                    abertos[dono]?.avisar("O clipe não está mais no projeto. A dublagem foi salva em Downloads/SmellsLikeTech.")
                }
            } catch (cancelada: CancellationException) {
                erro = "Cancelada."
            } catch (falha: Exception) {
                erro = falha.message ?: "A dublagem parou."
                abertos[dono]?.avisar(erro)
            } finally {
                atual = null
                fila.concluirExterno(trabalho, erro)
            }
        }
    }

    fun cancelar() { tarefa?.cancel() }
}
