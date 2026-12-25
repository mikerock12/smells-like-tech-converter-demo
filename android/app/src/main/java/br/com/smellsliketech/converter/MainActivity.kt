package br.com.smellsliketech.converter

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import br.com.smellsliketech.converter.cloudsync.ServicoDeCloudSync
import br.com.smellsliketech.converter.conversao.Saida
import br.com.smellsliketech.converter.player.DestinoDoPlayer
import br.com.smellsliketech.converter.player.PlayerActivity
import br.com.smellsliketech.converter.player.PonteDoPlayer
import br.com.smellsliketech.converter.player.ServicoDoPlayer
import br.com.smellsliketech.converter.player.iniciarCloudSyncSeDevido
import br.com.smellsliketech.converter.ui.Oficina
import br.com.smellsliketech.converter.ui.OficinaViewModel
import br.com.smellsliketech.converter.ui.TemaDoConverter

class MainActivity : ComponentActivity() {
    private val modelo: OficinaViewModel by viewModels()
    private val notificacoes = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val armazenamento = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    private val escolher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) modelo.adicionar(uris)
    }

    /** Uma pasta inteira; nulo quando a pessoa desistiu. */
    private val escolherPasta = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> modelo.adicionarPasta(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        IdiomaDoApp.inicializar(this)
        MemoriaDoApp.ligar(this)
        // O app é sempre escuro: ícones claros nas barras, mesmo com o celular no tema claro.
        JanelaDoApp.preparar(window)
        if (savedInstanceState == null) receber(intent)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getPreferences(MODE_PRIVATE).getBoolean("notificacoes-pedidas", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("notificacoes-pedidas", true).apply()
            notificacoes.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        // Android 9: sem esta permissão os resultados não chegam a Downloads (veja Saida).
        if (Saida.precisaDePermissao(this)) armazenamento.launch(Saida.PERMISSOES)
        setContent {
            TemaDoConverter {
                // "*/*" para converter (documentos vêm com dezenas de tipos, e o app recusa o que
                // não converte); áudio e vídeo para transcrever.
                CompositionLocalProvider(LocalLayoutDirection provides if (IdiomaDoApp.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    Oficina(
                        modelo,
                        escolherPasta = {
                            try { escolherPasta.launch(null) }
                            catch (_: ActivityNotFoundException) { modelo.aviso = "Este aparelho não tem o seletor de pastas. Use Escolher arquivos." }
                        },
                    ) { tipos -> escolher.launch(tipos) }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receber(intent)
    }

    override fun onResume() {
        super.onResume()
        modelo.atualizarSituacao()
        iniciarCloudSyncSeDevido(this)
    }

    /** "Compartilhar → Converter": arquivos entram na oficina; texto puro vai para a narração. */
    private fun receber(intent: Intent?) {
        if (intent?.getBooleanExtra(ServicoDeCloudSync.EXTRA_ABRIR_CLOUD_SYNC, false) == true) {
            modelo.mostrarCloudSync = true
            return
        }
        when (intent?.action) {
            ServicoDoPlayer.ABRIR_TELA -> {
                if (modelo.arquivoDoPlayer != null) modelo.tela = OficinaViewModel.Tela.PLAYER
            }
            PonteDoPlayer.ACAO -> when (val pedido = PonteDoPlayer.consumir()) {
                is PonteDoPlayer.Pedido.Estudio -> {
                    modelo.envioDoPlayer = pedido.envio
                    modelo.envioDoPlayerAvulso = true
                    modelo.tela = when (pedido.envio.destino) {
                        DestinoDoPlayer.VIDEO -> OficinaViewModel.Tela.ESTUDIO
                        DestinoDoPlayer.IMAGEM -> OficinaViewModel.Tela.IMAGEM
                        DestinoDoPlayer.MUSICA -> OficinaViewModel.Tela.MUSICA
                    }
                }
                is PonteDoPlayer.Pedido.Converter -> {
                    modelo.tela = OficinaViewModel.Tela.INICIO
                    modelo.adicionarDoPlayer(pedido.uri, pedido.intervalo)
                }
                is PonteDoPlayer.Pedido.Dublar -> {
                    modelo.tela = OficinaViewModel.Tela.INICIO
                    modelo.adicionarParaDublar(pedido.uri)
                }
                null -> Unit
            }
            // Pedido explícito a esta atividade (testes, versões antigas): o Player abre dentro do app.
            // "Abrir com" de outros apps chega à PlayerActivity, que roda à parte.
            Intent.ACTION_VIEW -> {
                val uri = intent.data
                if (uri != null && PlayerActivity.aceita(uri, packageName)) {
                    modelo.arquivoDoPlayer = uri
                    modelo.tela = OficinaViewModel.Tela.PLAYER
                } else if (uri != null && uri.host == "converter.smellsliketech.com.br" && uri.path == "/cloud-sync/callback") {
                    val ticket = uri.getQueryParameter("ticket")
                    if (!ticket.isNullOrEmpty()) {
                        modelo.cloudSyncTicket = ticket
                        modelo.mostrarCloudSync = true
                    }
                }
            }
            Intent.ACTION_SEND -> {
                val arquivo = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
                if (arquivo != null) modelo.adicionar(listOf(arquivo), intent.type)
                else intent.getStringExtra(Intent.EXTRA_TEXT)?.let { modelo.textoParaNarrar = it }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val arquivos = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                arquivos?.let { modelo.adicionar(it, intent.type) }
            }
        }
    }
}
