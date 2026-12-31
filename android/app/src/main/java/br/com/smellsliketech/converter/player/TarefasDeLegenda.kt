package br.com.smellsliketech.converter.player

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import br.com.smellsliketech.converter.R
import br.com.smellsliketech.converter.conversao.FilaDeConversoes
import br.com.smellsliketech.converter.conversao.ModeloWhisper
import br.com.smellsliketech.converter.conversao.Trabalho
import br.com.smellsliketech.converter.traduz
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Uma transcrição, tradução ou download de tradutor em andamento para um arquivo aberto no Player. */
internal class TarefaDeLegenda(val uri: Uri, val nome: String, val transcricao: Boolean) {
    /** Só existe depois da conferência do cache: é o que aparece na notificação. */
    var trabalho by mutableStateOf<Trabalho?>(null)
        internal set
    internal var job: Job? = null
    fun cancelar() { job?.cancel() }
}

/**
 * Trabalhos longos das legendas do Player. Transcrever leva minutos, então o trabalho pertence ao
 * processo e não à tela: girar o aparelho, abrir outro app, apagar a tela ou fechar o Player não o
 * interrompe. O [br.com.smellsliketech.converter.conversao.ServicoDeConversao] segura a CPU e mostra
 * a porcentagem e o tempo na barra de notificação. Um trabalho por vez, porque o Whisper usa todos os núcleos.
 */
internal object TarefasDeLegenda {
    private const val CANAL = "legendas-prontas"
    private const val NOTIFICACAO = 47
    private const val SESSOES = 8

    private val escopo = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sessoes = LinkedHashMap<Uri, SessaoDeLegendas>(SESSOES, .75f, true)
    private var tradutor: TraducaoDeLegendas? = null

    var atual by mutableStateOf<TarefaDeLegenda?>(null)
        private set

    /** As trilhas de um arquivo continuam as mesmas quando a tela é recriada ou o Player volta a ele. */
    fun sessao(context: Context, uri: Uri): SessaoDeLegendas {
        sessoes[uri]?.let { return it }
        val nova = SessaoDeLegendas(context)
        sessoes[uri] = nova
        if (sessoes.size > SESSOES) sessoes.keys.firstOrNull { it != uri && it != atual?.uri }?.let { sessoes.remove(it) }
        return nova
    }

    fun tradutor(context: Context): TraducaoDeLegendas = tradutor ?: context.applicationContext.let { app ->
        TraducaoDeLegendas(File(app.filesDir, "modelos/traducao"),
            app.assets.open(TraducaoDeLegendas.CATALOGO).use { String(it.readBytes(), Charsets.UTF_8) })
    }.also { tradutor = it }

    fun transcrever(context: Context, fonte: Fonte, modelo: ModeloWhisper, idioma: String) {
        val app = context.applicationContext
        iniciar(app, fonte, true, "Legenda automática cancelada", "Não foi possível gerar a legenda automática.") { tarefa, sessao ->
            val destino = Destino(sessao, sessao.selecionada)
            val chave = LegendaAutomatica.chave(app, fonte.uri, modelo, idioma)
            val pronta = LegendaAutomatica.doCache(app, chave)
            val srt = pronta ?: run {
                var porcentagem = 0
                val trabalho = acompanhar(app, tarefa, "Legenda automática", midia = true)
                LegendaAutomatica.transcrever(app, fonte, modelo, idioma, chave, { porcentagem = it }, { restante ->
                    escopo.launch { FilaDeConversoes.obter(app).atualizarExterno(trabalho, "Transcrevendo", porcentagem, restante, estimar = false) }
                })
            }
            val trilha = Legendas.ler(FerramentasDeTexto(), "${fonte.nome} · ${traduz("Legenda automática")}", srt.toByteArray())
            when {
                !destino.abrir(trilha) -> "Legenda automática pronta. Toque em Gerar legenda automática para carregá-la."
                pronta != null -> "Legenda automática carregada do cache"
                else -> "Legenda automática pronta"
            }
        }
    }

    fun baixarTradutor(context: Context, fonte: Fonte, viaIngles: Boolean) {
        val app = context.applicationContext
        iniciar(app, fonte, false, "Tradução cancelada.", "Não foi possível traduzir a legenda.") { tarefa, _ ->
            val trabalho = acompanhar(app, tarefa, "Tradutor de legendas", midia = false)
            tradutor(app).baixar(viaIngles) { fracao ->
                escopo.launch { FilaDeConversoes.obter(app).atualizarExterno(trabalho, "Baixando tradutor…", (fracao * 100).toInt()) }
            }
            null
        }
    }

    fun traduzir(context: Context, fonte: Fonte, origem: TrilhaDeLegenda, viaIngles: Boolean) {
        val app = context.applicationContext
        iniciar(app, fonte, false, "Tradução cancelada.", "Não foi possível traduzir a legenda.") { tarefa, sessao ->
            // A tradução abre na outra trilha; a original continua onde estava.
            val destino = Destino(sessao, 1 - sessao.selecionada)
            val trabalho = acompanhar(app, tarefa, "Traduzir a legenda", midia = false)
            val falas = tradutor(app).traduzir(origem.falas, viaIngles, andamento = {
                val feito = (it.etapa + it.feitas.toDouble() / it.total.coerceAtLeast(1)) / it.etapas.coerceAtLeast(1)
                escopo.launch { FilaDeConversoes.obter(app).atualizarExterno(trabalho, "Traduzindo…", (feito * 100).toInt()) }
            })
            val base = origem.nome.substringBefore(" · ").substringBeforeLast('.')
            val nome = "$base · ${traduz("Tradução para o português")}" + if (viaIngles) "" else " (${traduz("via inglês")})"
            if (destino.abrir(origem.copy(nome = nome, falas = falas))) "A tradução abriu na outra trilha de legenda."
            else "A outra trilha mudou durante a tradução. Remova uma legenda e traduza de novo."
        }
    }

    /** Tira o aviso de "pronta" da barra quando a pessoa já está vendo as legendas. */
    fun visto(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(NOTIFICACAO)

    /** Onde a legenda pronta abre, sem apagar o que a pessoa abriu ou editou durante a espera. */
    private class Destino(private val sessao: SessaoDeLegendas, private val trilha: Int) {
        private val antes = sessao.trilhas[trilha]

        fun abrir(nova: TrilhaDeLegenda): Boolean {
            val onde = when {
                sessao.trilhas[trilha] === antes -> trilha
                sessao.trilhas[1 - trilha] == null -> 1 - trilha
                else -> return false
            }
            sessao.trilhas[onde] = nova
            sessao.selecionada = onde
            return true
        }
    }

    private fun iniciar(
        app: Context, fonte: Fonte, transcricao: Boolean, cancelada: String, falha: String,
        fazer: suspend (TarefaDeLegenda, SessaoDeLegendas) -> String?,
    ) {
        if (atual != null) return
        val sessao = sessao(app, fonte.uri)
        val tarefa = TarefaDeLegenda(fonte.uri, fonte.nome, transcricao)
        atual = tarefa
        sessao.aviso = null
        tarefa.job = escopo.launch {
            var erro: String? = null
            try {
                sessao.aviso = fazer(tarefa, sessao)
            } catch (cancelado: CancellationException) {
                erro = cancelada
                throw cancelado
            } catch (_: OutOfMemoryError) {
                erro = "O arquivo é grande demais para a memória deste celular."
            } catch (_: SecurityException) {
                erro = "O Android não deu acesso ao arquivo. Abra-o de novo no Player."
            } catch (e: Exception) {
                erro = e.message ?: falha
            } finally {
                if (erro != null) sessao.aviso = erro
                atual = null
                tarefa.trabalho?.let { trabalho ->
                    FilaDeConversoes.obter(app).concluirExterno(trabalho, erro)
                    if (erro != cancelada) avisarNaBarra(app, tarefa, sessao.aviso ?: "Concluído")
                }
            }
        }
    }

    private fun acompanhar(app: Context, tarefa: TarefaDeLegenda, titulo: String, midia: Boolean): Trabalho =
        FilaDeConversoes.obter(app).acompanhar("${traduz(titulo)} · ${tarefa.nome}", midia, destinoTela = "player",
            uris = listOf(tarefa.uri), abrir = telaDoArquivo(app, tarefa.uri)) { tarefa.cancelar() }.also { tarefa.trabalho = it }

    /** O toque volta ao mesmo Player (o avulso ou o do Converter) com o mesmo arquivo. */
    private fun telaDoArquivo(app: Context, uri: Uri) = Intent(app, ServicoDoPlayer.telaDoPlayer)
        .setAction(Intent.ACTION_VIEW).setData(uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Com o app em segundo plano, avisa que terminou (ou por que parou). Com ele aberto, a tela já mostra. */
    private fun avisarNaBarra(app: Context, tarefa: TarefaDeLegenda, texto: String) {
        val estado = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(estado)
        if (estado.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) return
        val barra = app.getSystemService(NotificationManager::class.java)
        barra.createNotificationChannel(NotificationChannel(CANAL, traduz("Legendas prontas"), NotificationManager.IMPORTANCE_DEFAULT))
        val abrir = PendingIntent.getActivity(app, NOTIFICACAO, telaDoArquivo(app, tarefa.uri),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        barra.notify(NOTIFICACAO, NotificationCompat.Builder(app, CANAL).setSmallIcon(R.drawable.ic_slt_player)
            .setContentTitle(tarefa.nome).setContentText(traduz(texto)).setStyle(NotificationCompat.BigTextStyle().bigText(traduz(texto)))
            .setContentIntent(abrir).setAutoCancel(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE).build())
    }
}
