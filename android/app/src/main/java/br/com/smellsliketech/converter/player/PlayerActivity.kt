package br.com.smellsliketech.converter.player

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.ViewModel
import br.com.smellsliketech.converter.IdiomaDoApp
import br.com.smellsliketech.converter.JanelaDoApp
import br.com.smellsliketech.converter.MainActivity
import br.com.smellsliketech.converter.cloudsync.ServicoDeCloudSync
import br.com.smellsliketech.converter.ui.TemaDoConverter

/**
 * O SLT Player avulso: abre um arquivo vindo de fora do app ("Abrir com") numa tarefa própria,
 * sem montar a tela inicial nem as ferramentas do Converter. Estúdios e conversão continuam na
 * [MainActivity]; o pedido segue por [PonteDoPlayer], porque as duas telas vivem no mesmo processo.
 */
class PlayerActivity : ComponentActivity() {
    class Estado : ViewModel() {
        var uri by mutableStateOf<Uri?>(null)
    }

    private val estado: Estado by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        IdiomaDoApp.inicializar(this)
        br.com.smellsliketech.converter.MemoriaDoApp.ligar(this)
        JanelaDoApp.preparar(window)
        if (savedInstanceState == null) receber(intent)
        setContent {
            TemaDoConverter {
                CompositionLocalProvider(LocalLayoutDirection provides if (IdiomaDoApp.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    TelaPlayer(
                        uri = estado.uri,
                        selecionar = { estado.uri = it },
                        voltar = { finish() },
                        converter = { uri, intervalo -> entregar(PonteDoPlayer.Pedido.Converter(uri, intervalo), uri) },
                        dublar = { uri -> entregar(PonteDoPlayer.Pedido.Dublar(uri), uri) },
                        encaminhar = { envio -> entregar(PonteDoPlayer.Pedido.Estudio(envio), envio.uri) },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receber(intent)
    }

    override fun onResume() {
        super.onResume()
        // O SLT Cloud continua com o Player avulso: mesmo agendamento da tela inicial.
        iniciarCloudSyncSeDevido(this)
    }

    private fun receber(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        if (aceita(uri, packageName)) estado.uri = uri
    }

    /** Passa o arquivo ao Converter (estúdio ou conversão) e fecha o Player avulso. */
    private fun entregar(pedido: PonteDoPlayer.Pedido, uri: Uri) {
        PonteDoPlayer.pendente = pedido
        val abrir = Intent(this, MainActivity::class.java).setAction(PonteDoPlayer.ACAO)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // A permissão de leitura veio para esta tarefa; repassá-la mantém o arquivo legível no estúdio.
        if (uri.scheme == "content") abrir.clipData = ClipData.newRawUri("", uri)
        startActivity(abrir)
        finish()
    }

    companion object {
        /** Arquivos de outros apps; os do próprio Converter abrem pela tela inicial. */
        fun aceita(uri: Uri, pacote: String) = uri.scheme == "content" && !uri.authority.isNullOrEmpty() &&
            uri.authority != "$pacote.arquivos" && uri.authority != "$pacote.figurinhas"

        /** Reabre um arquivo no Player avulso, por exemplo ao voltar do estúdio. */
        fun abrir(context: Context, uri: Uri) {
            val intent = Intent(context, PlayerActivity::class.java).setAction(Intent.ACTION_VIEW).setData(uri)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(intent)
        }
    }
}

/** Pedido do Player avulso para a [MainActivity]: as duas atividades dividem o processo. */
object PonteDoPlayer {
    const val ACAO = "br.com.smellsliketech.converter.player.DO_PLAYER_AVULSO"

    sealed interface Pedido {
        data class Estudio(val envio: EnvioDoPlayer) : Pedido
        data class Converter(val uri: Uri, val intervalo: IntervaloDoPlayer?) : Pedido
        data class Dublar(val uri: Uri) : Pedido
    }

    @Volatile var pendente: Pedido? = null

    fun consumir(): Pedido? = pendente.also { pendente = null }
}

/** Backup e sincronização automáticos do SLT Cloud, quando estiverem programados para agora. */
internal fun iniciarCloudSyncSeDevido(context: Context) {
    runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        val semCusto = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        ServicoDeCloudSync.iniciarAutomaticoSeDevido(context.applicationContext, semCusto)
    }
}
