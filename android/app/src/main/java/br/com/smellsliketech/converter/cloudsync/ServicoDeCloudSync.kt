package br.com.smellsliketech.converter.cloudsync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import br.com.smellsliketech.converter.IdiomaDoApp
import br.com.smellsliketech.converter.MainActivity
import br.com.smellsliketech.converter.R
import br.com.smellsliketech.converter.conversao.RecuperacaoDeTrabalho
import br.com.smellsliketech.converter.traduz
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale
import android.os.Looper
import android.os.Handler
import android.net.NetworkCapabilities
import android.net.ConnectivityManager

/**
 * Serviço persistente em primeiro plano (`dataSync`) do SLT Cloud Sync no Android.
 * Mantém sincronização e backup ativos mesmo ao sair da tela SLT Cloud, trocar de aplicativo
 * ou apagar a tela do celular, com barra de progresso, porcentagem, velocidade, ETA e botão Cancelar
 * diretamente na notificação do sistema.
 */
class ServicoDeCloudSync : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var workJob: Job? = null
    private var progressJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotifyMs = 0L

    override fun onCreate() {
        super.onCreate()
        IdiomaDoApp.inicializar(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CANAL_PROGRESSO, traduz("SLT Cloud — sincronização e backup"), NotificationManager.IMPORTANCE_LOW),
        )
        nm.createNotificationChannel(
            NotificationChannel(CANAL_CONCLUSAO, traduz("SLT Cloud — avisos de conclusão"), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCELAR -> {
                AndroidCloudSyncStore.requestCancel()
                return START_NOT_STICKY
            }
        }

        val modoBackup = intent?.action == ACTION_BACKUP
        // Disparada por um salvamento no estúdio ("A cada alteração"): roda em silêncio, só com o andamento.
        val automatico = intent?.getBooleanExtra(EXTRA_AUTOMATICO, false) == true
        val tituloBase = if (modoBackup) traduz("Backup SLT Cloud") else traduz("Sincronizando SLT Cloud")

        // Obrigatório chamar startForeground imediatamente ao iniciar via startForegroundService
        iniciarPrimeiroPlano(construirNotificacaoAndamento(tituloBase, null))

        if (workJob?.isActive == true || AndroidCloudSyncStore.isSyncActive()) {
            return START_NOT_STICKY
        }

        segurarCpu()
        val recoveryId = if (modoBackup) "cloud-backup" else "cloud-sync"
        RecuperacaoDeTrabalho.obter(applicationContext).registrarOperacao(
            id = recoveryId,
            tipo = if (modoBackup) RecuperacaoDeTrabalho.TIPO_CLOUD_BACKUP else RecuperacaoDeTrabalho.TIPO_CLOUD_SYNC,
            titulo = tituloBase,
            destinoTela = "cloud",
        )
        observarProgresso(tituloBase, recoveryId)

        workJob = scope.launch {
            val store = AndroidCloudSyncStore(applicationContext)
            try {
                if (modoBackup) {
                    val res = store.backupNowToCloud()
                    val limpeza = if (res.cleanedDuplicates > 0) " ${res.cleanedDuplicates} cópia(s) repetida(s) foram para a Lixeira." else ""
                    val msg = "Backup na nuvem concluído: ${res.pushedProjects} enviado(s), ${res.pulledProjects} recebido(s), ${res.totalActiveProjects} projeto(s) protegido(s).$limpeza"
                    AndroidCloudSyncStore.emitCompletionEvent(true, msg, res.quota)
                    if (!automatico) notificarConclusao(traduz("Backup SLT Cloud concluído"), msg)
                } else {
                    val res = store.syncNow()
                    val limpeza = if (res.cleanedDuplicates > 0) " ${res.cleanedDuplicates} cópia(s) repetida(s) foram para a Lixeira." else ""
                    val msg = "Sincronização e backup concluídos: ${res.pushedProjects} enviado(s), ${res.pulledProjects} recebido(s).$limpeza"
                    AndroidCloudSyncStore.emitCompletionEvent(true, msg, res.quota)
                    if (!automatico && (res.pushedProjects > 0 || res.pulledProjects > 0)) {
                        notificarConclusao(traduz("SLT Cloud sincronizado"), msg)
                    }
                }
            } catch (_: CancellationException) {
                val msg = "Sincronização cancelada."
                AndroidCloudSyncStore.emitCompletionEvent(false, msg)
            } catch (e: Exception) {
                val msg = "Erro no SLT Cloud: ${e.message ?: "falha na rede"}"
                AndroidCloudSyncStore.emitCompletionEvent(false, msg)
                // Automática: a falha aparece no SLT Cloud e a próxima abertura tenta de novo, sem alarde.
                if (!automatico) notificarConclusao(traduz("Falha no SLT Cloud"), msg)
            } finally {
                RecuperacaoDeTrabalho.obter(applicationContext).concluir(recoveryId)
                encerrarServico()
                // Houve salvamentos durante esta sincronização: envia também essas alterações.
                if (alteracaoPendente) {
                    alteracaoPendente = false
                    agendarEnvio(applicationContext)
                }
            }
        }

        return START_NOT_STICKY
    }

    private fun observarProgresso(tituloBase: String, recoveryId: String) {
        progressJob?.cancel()
        progressJob = scope.launch {
            AndroidCloudSyncStore.liveProgress.collect { p ->
                if (p == null || !p.isActive) return@collect
                RecuperacaoDeTrabalho.obter(applicationContext).atualizarProgresso(recoveryId, p.percent.toInt(), p.phase)
                val now = System.currentTimeMillis()
                if (now - lastNotifyMs < 500L && p.percent < 99.5f) return@collect
                lastNotifyMs = now
                iniciarPrimeiroPlano(construirNotificacaoAndamento(tituloBase, p))
            }
        }
    }

    private fun iniciarPrimeiroPlano(notificacao: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                startForeground(NOTIF_ID_ANDAMENTO, notificacao, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } catch (_: Exception) {
                getSystemService(NotificationManager::class.java).notify(NOTIF_ID_ANDAMENTO, notificacao)
            }
        } else {
            startForeground(NOTIF_ID_ANDAMENTO, notificacao)
        }
    }

    private fun construirNotificacaoAndamento(tituloBase: String, p: AndroidSyncProgress?): Notification {
        val abrirIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_ABRIR_CLOUD_SYNC, true)
        }
        val abrir = PendingIntent.getActivity(this, 10, abrirIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val cancelar = PendingIntent.getService(
            this,
            11,
            Intent(this, ServicoDeCloudSync::class.java).setAction(ACTION_CANCELAR),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val temBytes = p != null && p.totalBytes > 0L
        val pctInt = if (p != null && (temBytes || p.percent > 0f)) p.percent.toInt().coerceIn(0, 100) else 0
        val titulo = if (p != null && (temBytes || p.percent > 0f)) {
            "${traduz(p.phase)} — $pctInt%"
        } else {
            traduz(p?.phase ?: tituloBase)
        }
        val texto = if (p != null && temBytes) {
            val vel = p.bytesPerSecond?.takeIf { it > 0.0 }?.let { " · ${formatarBytes(it.toLong())}/s" } ?: ""
            val eta = formatarEta(p.etaSeconds)
            val prefix = if (p.detail.isNotBlank()) "${traduz(p.detail)} · " else ""
            "$prefix${formatarBytes(p.bytesTransferred)} / ${formatarBytes(p.totalBytes)}$vel · $eta"
        } else {
            p?.detail?.let { traduz(it) }?.ifBlank { traduz("Executando em segundo plano…") } ?: traduz("Executando em segundo plano…")
        }

        return NotificationCompat.Builder(this, CANAL_PROGRESSO)
            .setSmallIcon(R.drawable.ic_conversao)
            .setContentTitle(traduz(titulo))
            .setSubText(traduz("SLT Cloud · em segundo plano"))
            .setContentText(texto)
            .setStyle(NotificationCompat.BigTextStyle().bigText(texto))
            .setContentIntent(abrir)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setProgress(100, pctInt, !temBytes && pctInt == 0)
            .addAction(0, traduz("Cancelar"), cancelar)
            .build()
    }

    private fun notificarConclusao(titulo: String, mensagem: String) {
        val abrirIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_ABRIR_CLOUD_SYNC, true)
        }
        val abrir = PendingIntent.getActivity(this, 12, abrirIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notif = NotificationCompat.Builder(this, CANAL_CONCLUSAO)
            .setSmallIcon(R.drawable.ic_conversao)
            .setContentTitle(traduz(titulo))
            .setContentText(traduz(mensagem))
            .setStyle(NotificationCompat.BigTextStyle().bigText(traduz(mensagem)))
            .setContentIntent(abrir)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID_CONCLUSAO, notif)
    }

    private fun segurarCpu() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "${packageName}:cloudsync",
        ).apply {
            setReferenceCounted(false)
            acquire(6L * 60L * 60L * 1000L)
        }
    }

    private fun encerrarServico() {
        progressJob?.cancel()
        progressJob = null
        if (wakeLock?.isHeld == true) wakeLock?.release()
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (wakeLock?.isHeld == true) wakeLock?.release()
        wakeLock = null
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val EXTRA_ABRIR_CLOUD_SYNC = "abrir_cloud_sync"
        private const val EXTRA_AUTOMATICO = "automatico"
        /** Espera depois do último salvamento antes de enviar (junta uma sequência de ajustes num envio só). */
        private const val ESPERA_APOS_SALVAR_MS = 4_000L
        private val principal by lazy { Handler(Looper.getMainLooper()) }
        @Volatile private var alteracaoPendente = false
        private var envioAgendado: Runnable? = null

        /**
         * Chamado pelos estúdios (Música, Vídeo, Imagem e Figurinhas) depois de gravar o projeto no aparelho.
         * Com o SLT Cloud conectado em "A cada alteração", envia a mudança em segundo plano: numa alteração
         * pequena só o JSON do projeto sobe (as mídias já estão no Drive e o hash delas vem do cache); numa
         * grande (separação por IA, restauração) só os arquivos novos. O estúdio nunca espera por isso.
         */
        fun aoSalvarProjeto(context: Context) {
            val appCtx = context.applicationContext
            Thread {
                runCatching {
                    val store = AndroidCloudSyncStore(appCtx)
                    val sess = store.currentSession ?: return@runCatching
                    if (sess.deletionPending) return@runCatching
                    val cfg = store.loadAutoBackupConfig()
                    if (cfg.schedule != "on_change") return@runCatching
                    if (cfg.wifiOnly && !redeSemCusto(appCtx)) return@runCatching
                    agendarEnvio(appCtx)
                }
            }.apply { isDaemon = true; name = "slt-cloud-on-change" }.start()
        }

        private fun agendarEnvio(appCtx: Context) {
            principal.post {
                envioAgendado?.let { principal.removeCallbacks(it) }
                val r = Runnable {
                    envioAgendado = null
                    if (AndroidCloudSyncStore.isSyncActive()) {
                        alteracaoPendente = true
                    } else {
                        runCatching {
                            val i = Intent(appCtx, ServicoDeCloudSync::class.java)
                                .setAction(ACTION_SYNC)
                                .putExtra(EXTRA_AUTOMATICO, true)
                            ContextCompat.startForegroundService(appCtx, i)
                        }
                        // Se o sistema não deixar iniciar agora (app em segundo plano), a alteração fica na
                        // fila e sobe na próxima abertura do app ("A cada alteração" confere a fila).
                    }
                }
                envioAgendado = r
                principal.postDelayed(r, ESPERA_APOS_SALVAR_MS)
            }
        }

        private fun redeSemCusto(context: Context): Boolean = runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }.getOrDefault(false)
        private const val CANAL_PROGRESSO = "slt_cloud_sync_progress"
        private const val CANAL_CONCLUSAO = "slt_cloud_sync_done"
        private const val NOTIF_ID_ANDAMENTO = 4201
        private const val NOTIF_ID_CONCLUSAO = 4202
        private const val ACTION_SYNC = "br.com.smellsliketech.converter.cloudsync.SYNC"
        private const val ACTION_BACKUP = "br.com.smellsliketech.converter.cloudsync.BACKUP"
        private const val ACTION_CANCELAR = "br.com.smellsliketech.converter.cloudsync.CANCEL"

        /**
         * `automatico`: disparada pelo app (ao abrir ou ao salvar). Roda em segundo plano e em silêncio: só a
         * notificação discreta de andamento, sem aviso de conclusão nem de erro (os detalhes ficam no SLT Cloud).
         */
        fun iniciarSincronizacao(context: Context, automatico: Boolean = false) {
            if (AndroidCloudSyncStore.isSyncActive()) return
            val i = Intent(context.applicationContext, ServicoDeCloudSync::class.java)
                .setAction(ACTION_SYNC)
                .putExtra(EXTRA_AUTOMATICO, automatico)
            ContextCompat.startForegroundService(context.applicationContext, i)
        }

        fun iniciarBackup(context: Context, automatico: Boolean = false) {
            if (AndroidCloudSyncStore.isSyncActive()) return
            val i = Intent(context.applicationContext, ServicoDeCloudSync::class.java).setAction(ACTION_BACKUP)
                .putExtra(EXTRA_AUTOMATICO, automatico)
            ContextCompat.startForegroundService(context.applicationContext, i)
        }

        fun cancelar(context: Context) {
            AndroidCloudSyncStore.requestCancel()
            runCatching {
                context.applicationContext.startService(
                    Intent(context.applicationContext, ServicoDeCloudSync::class.java).setAction(ACTION_CANCELAR),
                )
            }
        }

        fun iniciarAutomaticoSeDevido(context: Context, isUnmeteredNetwork: Boolean) {
            if (AndroidCloudSyncStore.isSyncActive()) return
            val appCtx = context.applicationContext
            Thread {
                runCatching {
                    val store = AndroidCloudSyncStore(appCtx)
                    if (!AndroidCloudSyncStore.isSyncActive() && store.isAutoBackupDue(isUnmeteredNetwork)) {
                        iniciarSincronizacao(appCtx, automatico = true)
                    }
                }
            }.apply { isDaemon = true; name = "slt-cloud-auto-check" }.start()
        }

        private fun formatarBytes(bytes: Long): String {
            val gib = 1024.0 * 1024.0 * 1024.0
            val mib = 1024.0 * 1024.0
            return when {
                bytes >= gib -> String.format(Locale.getDefault(), "%.2f GiB", bytes / gib)
                bytes >= mib -> String.format(Locale.getDefault(), "%.1f MiB", bytes / mib)
                bytes >= 1024L -> String.format(Locale.getDefault(), "%.1f KiB", bytes / 1024.0)
                else -> "$bytes B"
            }
        }

        private fun formatarEta(segundos: Long?): String {
            if (segundos == null || segundos <= 0L) return "Calculando tempo restante…"
            val h = segundos / 3600L
            val m = (segundos % 3600L) / 60L
            val s = segundos % 60L
            return when {
                h >= 1L -> "~${h}h ${m} min restantes"
                m >= 1L -> "~${m} min ${s} s restantes"
                else -> "~${s.coerceAtLeast(1L)} s restantes"
            }
        }
    }
}
