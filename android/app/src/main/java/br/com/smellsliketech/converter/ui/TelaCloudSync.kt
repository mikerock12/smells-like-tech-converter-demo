package br.com.smellsliketech.converter.ui

import br.com.smellsliketech.converter.traduzNumerada
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.smellsliketech.converter.cloudsync.AndroidAutoBackupConfig
import br.com.smellsliketech.converter.cloudsync.AndroidCloudProject
import br.com.smellsliketech.converter.cloudsync.AndroidCloudQuota
import br.com.smellsliketech.converter.cloudsync.AndroidCloudSyncStore
import br.com.smellsliketech.converter.cloudsync.AndroidCloudTrashItem
import br.com.smellsliketech.converter.cloudsync.CloudSyncDuplicates
import br.com.smellsliketech.converter.cloudsync.PortableBackupCodec
import br.com.smellsliketech.converter.cloudsync.ServicoDeCloudSync
import br.com.smellsliketech.converter.traduz
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val FREQUENCIAS_BACKUP = listOf(
    "manual" to "Manual",
    "on_open" to "Ao abrir o app",
    "daily" to "1 vez por dia",
    "weekly" to "1 vez por semana",
    "on_change" to "A cada alteração",
)

private val FILTROS_MODULO = listOf(
    "todos" to "Todos",
    "music-studio" to "Música",
    "stickers" to "Figurinhas",
    "video-studio" to "Vídeo",
    "image-editor" to "Imagem",
)

private fun rotuloModulo(moduleId: String): String = when (moduleId) {
    "music-studio" -> "Estúdio Musical"
    "stickers" -> "Figurinhas"
    "video-studio" -> "Estúdio de Vídeo"
    "image-editor" -> "Estúdio de Imagem"
    else -> moduleId
}

private fun rotuloEstado(syncState: String): String = when (syncState) {
    "synced" -> "na nuvem"
    "queued" -> "aguardando envio"
    "localOnly" -> "só neste aparelho"
    "restorePending" -> "restaurando"
    "failedRetryable" -> "nova tentativa na próxima sincronização"
    "conflict" -> "aguardando envio"
    "remoteOnly" -> "só na nuvem"
    else -> syncState
}

private fun formatarBytes(bytes: Long?): String {
    if (bytes == null || bytes < 0L) return "—"
    val gib = 1024.0 * 1024.0 * 1024.0
    val mib = 1024.0 * 1024.0
    return when {
        bytes >= gib -> String.format(Locale.getDefault(), "%.2f GiB", bytes / gib)
        bytes >= mib -> String.format(Locale.getDefault(), "%.1f MiB", bytes / mib)
        bytes >= 1024L -> String.format(Locale.getDefault(), "%.1f KiB", bytes / 1024.0)
        else -> "$bytes B"
    }
}

private fun formatarHorario(ms: Long): String {
    if (ms <= 0L) return traduz("Nunca")
    return SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(ms))
}

private fun formatarDataPtBr(ms: Long?): String {
    if (ms == null || ms <= 0L) return "—"
    return SimpleDateFormat("dd/MM/yyyy", Locale("pt", "BR")).format(Date(ms))
}

private fun formatarEta(segundos: Long?): String {
    if (segundos == null || segundos <= 0L) return traduz("Calculando tempo restante…")
    val h = segundos / 3600L
    val m = (segundos % 3600L) / 60L
    val s = segundos % 60L
    return when {
        h >= 1L -> traduz("~{0}h {1} min restantes", h, m)
        m >= 1L -> traduz("~{0} min {1} s restantes", m, s)
        else -> traduz("~{0} s restantes", s.coerceAtLeast(1L))
    }
}

/**
 * Central SLT Cloud no Android (Jetpack Compose Material 3):
 * - Conexão opcional Google Drive via navegador + PKCE + App Link HTTPS + Android Keystore.
 * - Sincronização manual, backup imediato na nuvem e agendamento automático (manual, ao abrir, diário, semanal, a cada alteração).
 * - Projetos multi-módulo, Lixeira de 90 dias (restaurar / excluir definitivamente).
 * - Exportar, verificar e importar backups portáveis `.sltbackup` via SAF mesmo sem conta Google.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TelaCloudSync(
    ticketRecebido: String?,
    consumirTicket: () -> Unit,
    abrirProjeto: (moduleId: String, projectId: String) -> Unit = { _, _ -> },
    voltar: () -> Unit,
) {
    BackHandler(onBack = voltar)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { AndroidCloudSyncStore(context) }

    var session by remember { mutableStateOf(store.currentSession) }
    var quota by remember { mutableStateOf<AndroidCloudQuota?>(null) }
    var autoConfig by remember { mutableStateOf(store.loadAutoBackupConfig()) }
    var projects by remember { mutableStateOf<List<AndroidCloudProject>>(emptyList()) }
    var trash by remember { mutableStateOf<List<AndroidCloudTrashItem>>(emptyList()) }
    var filtroModulo by remember { mutableStateOf("todos") }
    var pesquisa by remember { mutableStateOf("") }
    var excluindo by remember { mutableStateOf<AndroidCloudProject?>(null) }
    var senhaBackup by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var ocupado by remember { mutableStateOf(false) }
    var ultimoTicketProcessado by remember { mutableStateOf<String?>(null) }
    // Fluxo de exclusão da conta do SLT Cloud Sync (aviso -> código de 8 caracteres -> pendente 30 dias)
    var etapaExclusaoConta by remember { mutableStateOf("fechado") } // fechado | aviso | codigo
    var codigoExclusaoConta by remember { mutableStateOf("") }
    var erroExclusaoConta by remember { mutableStateOf<String?>(null) }
    var enviandoExclusaoConta by remember { mutableStateOf(false) }
    val syncProgress by AndroidCloudSyncStore.liveProgress.collectAsState()
    val sincronizando by AndroidCloudSyncStore.isRunning.collectAsState()
    val ultimoEvento by AndroidCloudSyncStore.lastEvent.collectAsState()

    // Lê o catálogo fora da thread da interface: a tela nunca trava, mesmo com muitos projetos.
    fun recarregar() {
        scope.launch {
            val lido = withContext(Dispatchers.IO) {
                runCatching {
                    listOf(store.currentSession, store.loadAutoBackupConfig(),
                        store.listProjects().filter { it.lifecycle == "ACTIVE" }, store.listTrash())
                }.getOrNull()
            } ?: return@launch
            @Suppress("UNCHECKED_CAST")
            session = lido[0] as? br.com.smellsliketech.converter.cloudsync.AndroidCloudSession
            autoConfig = lido[1] as AndroidAutoBackupConfig
            @Suppress("UNCHECKED_CAST")
            projects = lido[2] as List<AndroidCloudProject>
            @Suppress("UNCHECKED_CAST")
            trash = lido[3] as List<AndroidCloudTrashItem>
        }
    }

    LaunchedEffect(ultimoEvento?.id) {
        val ev = ultimoEvento ?: return@LaunchedEffect
        status = ev.message
        if (ev.quota != null) quota = ev.quota
        recarregar()
    }

    LaunchedEffect(Unit) {
        recarregar()
        if (!AndroidCloudSyncStore.isSyncActive()) {
            withContext(Dispatchers.IO) { runCatching { store.ingestAllLocalProjects(emitStandaloneProgress = true) } }
            recarregar()
        }
        if (store.currentSession != null) {
            if (!AndroidCloudSyncStore.isSyncActive()) {
                runCatching { withContext(Dispatchers.IO) { store.refreshSessionFromServer() } }
            }
            if (store.currentSession?.deletionPending != true) {
                val q = runCatching { withContext(Dispatchers.IO) { store.fetchDriveQuota() } }.getOrNull()
                if (q != null) quota = q
            }
            recarregar()
        }
    }

    // Executa a troca do ticket no scope da tela (não no LaunchedEffect keyed pelo ticket),
    // evitando que consumirTicket() cancele a coroutine com "The coroutine scope left the composition".
    LaunchedEffect(ticketRecebido) {
        val t = ticketRecebido
        if (t.isNullOrEmpty() || t == ultimoTicketProcessado) return@LaunchedEffect
        ultimoTicketProcessado = t
        consumirTicket()
        scope.launch {
            ocupado = true
            try {
                withContext(Dispatchers.IO) { store.exchangeDeviceTicket(t) }
                recarregar()
                val q = runCatching { withContext(Dispatchers.IO) { store.fetchDriveQuota() } }.getOrNull()
                if (q != null) quota = q
                status = "Conta Google conectada ao SLT Cloud Sync."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = traduz("Falha ao concluir login: {0}", e.message?.let { traduzNumerada(it) } ?: "null")
            } finally {
                ocupado = false
            }
        }
    }

    val exportarLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            ocupado = true
            try {
                val pwd = senhaBackup.ifBlank { null }
                val (bytes, sha, count) = withContext(Dispatchers.IO) { store.exportPortableBackupBytes(pwd) }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                }
                status = traduz("Backup exportado ({0} projeto(s), SHA-256 {1}…).", count, sha.take(16))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = traduz("Erro ao exportar backup: {0}", e.message?.let { traduzNumerada(it) } ?: "null")
            } finally {
                ocupado = false
            }
        }
    }

    val verificarLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            ocupado = true
            try {
                val raw = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Arquivo vazio")
                }
                val pwd = senhaBackup.ifBlank { null }
                val res = withContext(Dispatchers.IO) { PortableBackupCodec.readAndVerify(raw, pwd) }
                status = traduz("Backup íntegro · Modo: {0} · Projetos: {1} · Ativos: {2} · Criptografado: {3}", res.report.kind, res.report.projectsCount, res.report.assetsCount, traduz(if (res.report.encrypted) "Sim" else "Não"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = traduz("Verificação falhou: {0}", e.message?.let { traduzNumerada(it) } ?: "null")
            } finally {
                ocupado = false
            }
        }
    }

    val importarLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            ocupado = true
            try {
                val raw = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Arquivo vazio")
                }
                val pwd = senhaBackup.ifBlank { null }
                val count = withContext(Dispatchers.IO) { store.importPortableBackupBytes(raw, pwd, copyOnConflict = true) }
                recarregar()
                status = traduz("Importação concluída: {0} projeto(s) adicionado(s) localmente.", count)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = traduz("Importação falhou: {0}", e.message?.let { traduzNumerada(it) } ?: "null")
            } finally {
                ocupado = false
            }
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = voltar) { Text(traduz("← Voltar")) }
                Text(traduz("SLT Cloud"), fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            }

            Text(
                traduz("Sincronize projetos entre celular, PC e navegador usando seu próprio Google Drive (appDataFolder), ou exporte backups .sltbackup sem conta."),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            status?.let { msg ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Cores.laranja),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Text(traduzNumerada(msg), Modifier.padding(12.dp), fontSize = 13.sp)
                }
            }

            syncProgress?.takeIf { it.isActive }?.let { p ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Cores.laranja),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val temBytes = p.totalBytes > 0L
                        val tituloProg = if (temBytes || p.percent > 0f) {
                            "${traduz(p.phase)} — ${p.percent.toInt()}%"
                        } else {
                            p.phase
                        }
                        Text(tituloProg, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        if (p.detail.isNotBlank()) {
                            Text(traduzNumerada(p.detail), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (temBytes || p.percent > 0f) {
                            LinearProgressIndicator(
                                progress = { (p.percent / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        val resumo = if (temBytes) {
                            val vel = p.bytesPerSecond?.takeIf { it > 0.0 }?.let { " · ${formatarBytes(it.toLong())}/s" } ?: ""
                            "${formatarBytes(p.bytesTransferred)} / ${formatarBytes(p.totalBytes)}$vel · ${formatarEta(p.etaSeconds)}"
                        } else {
                            traduz("Operação em segundo plano — continua mesmo saindo desta tela ou apagando a tela.")
                        }
                        Text(resumo, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (sincronizando) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    traduz("Ativo na barra de notificações"),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                OutlinedButton(onClick = { ServicoDeCloudSync.cancelar(context) }) {
                                    Text(traduz("Cancelar"))
                                }
                            }
                        }
                    }
                }
            }

            // 1. Conta Google Drive + ações imediatas (Sincronizar agora / Fazer backup agora)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, Cores.borda),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(traduz("Conta Google Drive"), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    val s = session
                    if (s != null) {
                        Text(
                            if (s.deletionPending) {
                                traduz("Exclusão pendente ({0}) · Sincronização pausada", s.emailMasked)
                            } else {
                                traduz("Conectado ({0}) · Lixeira 90d automática: {1}", s.emailMasked, traduz(if (s.maintenanceEnabled) "Ativa" else "Pendente"))
                            },
                            fontSize = 13.sp,
                        )
                        if (s.deletionPending) {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)),
                            ) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        traduz("Sua conta do SLT Cloud Sync será apagada definitivamente em {0}. Até lá, você pode desfazer a exclusão em /cloud-sync ou no app.", formatarDataPtBr(s.deletionScheduledFor)),
                                        fontSize = 13.sp,
                                    )
                                    Button(
                                        enabled = !ocupado && !enviandoExclusaoConta,
                                        onClick = {
                                            scope.launch {
                                                ocupado = true
                                                try {
                                                    withContext(Dispatchers.IO) {
                                                        store.cancelAccountDeletion()
                                                        runCatching { store.refreshSessionFromServer() }
                                                    }
                                                    val q = runCatching { withContext(Dispatchers.IO) { store.fetchDriveQuota() } }.getOrNull()
                                                    if (q != null) quota = q
                                                    recarregar()
                                                    status = "Exclusão desfeita. Sua conta do SLT Cloud Sync voltou ao normal e a sincronização foi reativada."
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (e: Exception) {
                                                    status = e.message ?: "Não foi possível desfazer a exclusão."
                                                } finally {
                                                    ocupado = false
                                                }
                                            }
                                        },
                                    ) {
                                        Text(traduz("Desfazer exclusão"))
                                    }
                                }
                            }
                        }
                        if (!s.deletionPending) {
                            quota?.takeIf { it.available }?.let { q ->
                                val livre = if (q.limitBytes != null && q.usageBytes != null) (q.limitBytes - q.usageBytes).coerceAtLeast(0L) else null
                                Text(
                                    traduz("Google Drive: {0} usados / {1} total ({2} livres)", formatarBytes(q.usageBytes), formatarBytes(q.limitBytes), formatarBytes(livre)),
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Text(
                            traduz("Última sincronização: {0} · Último backup na nuvem: {1}", formatarHorario(autoConfig.lastSyncAtMs), formatarHorario(autoConfig.lastBackupAtMs)),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                enabled = !ocupado && !sincronizando && !s.deletionPending,
                                onClick = {
                                    status = "Sincronização iniciada em segundo plano (acompanhe também nas notificações)."
                                    ServicoDeCloudSync.iniciarSincronizacao(context)
                                },
                            ) {
                                Text(traduz("Sincronizar agora"))
                            }
                            Button(
                                enabled = !ocupado && !sincronizando && !s.deletionPending,
                                onClick = {
                                    status = "Backup na nuvem iniciado em segundo plano (acompanhe também nas notificações)."
                                    ServicoDeCloudSync.iniciarBackup(context)
                                },
                            ) {
                                Text(traduz("Fazer backup agora"))
                            }
                            OutlinedButton(
                                enabled = !ocupado && !sincronizando,
                                onClick = {
                                    store.logoutThisDevice()
                                    quota = null
                                    recarregar()
                                    status = "Sessão encerrada neste aparelho. Projetos locais preservados."
                                },
                            ) {
                                Text(traduz("Sair deste aparelho"))
                            }
                            if (!s.deletionPending) {
                                OutlinedButton(
                                    enabled = !ocupado && !sincronizando && !enviandoExclusaoConta,
                                    onClick = {
                                        erroExclusaoConta = null
                                        codigoExclusaoConta = ""
                                        etapaExclusaoConta = "aviso"
                                    },
                                ) {
                                    Text(traduz("Apagar minha conta do Cloud Sync"))
                                }
                            }
                        }
                    } else {
                        Text(
                            traduz("Modo local ativo. Ao conectar, o navegador abrirá o consentimento Google limitado a drive.appdata. Sessão cifrada no Android Keystore."),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            enabled = !ocupado,
                            onClick = {
                                val url = store.buildOAuthStartUrl()
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            },
                        ) {
                            Text(traduz("Conectar Google Drive"))
                        }
                    }
                }
            }

            // 2. Backup e sincronização automática
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, Cores.borda),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(traduz("Backup e sincronização automática"), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        traduz("Escolha quando o Converter sincroniza e envia backups automáticos para o seu Google Drive:"),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FREQUENCIAS_BACKUP.forEach { (id, rotulo) ->
                            FilterChip(
                                selected = autoConfig.schedule == id,
                                onClick = {
                                    val nova = autoConfig.copy(schedule = id)
                                    store.saveAutoBackupConfig(nova)
                                    autoConfig = nova
                                    status = traduz("Backup automático definido para: {0}.", traduz(rotulo))
                                },
                                label = { Text(traduz(rotulo)) },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(traduz("Sincronizar e fazer backup somente no Wi-Fi"), fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Switch(
                            checked = autoConfig.wifiOnly,
                            onCheckedChange = { marcado ->
                                val nova = autoConfig.copy(wifiOnly = marcado)
                                store.saveAutoBackupConfig(nova)
                                autoConfig = nova
                            },
                        )
                    }
                }
            }

            // 3. Backup portátil .sltbackup
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, Cores.borda),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(traduz("Backup portátil (.sltbackup)"), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        traduz("Funciona offline e sem conta Google. Senha opcional protege com AES-256-GCM (senha perdida não tem recuperação)."),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = senhaBackup,
                        onValueChange = { senhaBackup = it },
                        label = { Text(traduz("Senha opcional do backup")) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !ocupado, onClick = { exportarLauncher.launch("slt-converter-backup.sltbackup") }) {
                            Text(traduz("Exportar"))
                        }
                        OutlinedButton(enabled = !ocupado, onClick = { verificarLauncher.launch(arrayOf("*/*")) }) {
                            Text(traduz("Verificar"))
                        }
                        OutlinedButton(enabled = !ocupado, onClick = { importarLauncher.launch(arrayOf("*/*")) }) {
                            Text(traduz("Importar"))
                        }
                    }
                }
            }

            // 4. Projetos
            val projetosDoModulo = if (filtroModulo == "todos") projects else projects.filter { it.moduleId == filtroModulo }
            val projetosFiltrados = projetosDoModulo
                .filter { CloudSyncDuplicates.matchesProjectSearch(it.title, pesquisa) }
                .sortedWith(compareBy<AndroidCloudProject>({ it.title.lowercase() }, { it.projectId }))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, Cores.borda),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(traduz("Meus projetos ({0})", projetosFiltrados.size.toString()), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        FILTROS_MODULO.forEach { (id, rotulo) ->
                            FilterChip(
                                selected = filtroModulo == id,
                                onClick = { filtroModulo = id },
                                label = { Text(traduz(rotulo)) },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = pesquisa,
                        onValueChange = { pesquisa = it },
                        label = { Text(traduz("Pesquisar projetos")) },
                        placeholder = { Text(traduz("Digite parte do nome")) },
                        singleLine = true,
                        trailingIcon = if (pesquisa.isNotEmpty()) {
                            { TextButton(onClick = { pesquisa = "" }) { Text("✕") } }
                        } else {
                            null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (projetosFiltrados.isEmpty()) {
                        Text(
                            if (pesquisa.isNotBlank() && projetosDoModulo.isNotEmpty()) {
                                traduz("Nenhum projeto encontrado para \"{0}\".", pesquisa.trim())
                            } else {
                                traduz("Nenhum projeto registrado no SLT Cloud ainda.")
                            },
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        projetosFiltrados.forEach { p ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(p.title, fontWeight = FontWeight.Medium)
                                    Text(
                                        "${traduz(rotuloModulo(p.moduleId))} · ${traduz(rotuloEstado(p.syncState))} · ${formatarBytes(p.estimatedBytes)}",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (!p.onDevice) {
                                    TextButton(
                                        enabled = !sincronizando,
                                        onClick = {
                                            store.downloadToDevice(p.projectId)
                                            recarregar()
                                            status = traduz("\"{0}\" será baixado neste aparelho agora.", p.title)
                                            ServicoDeCloudSync.iniciarSincronizacao(context)
                                        },
                                    ) {
                                        Text(traduz("Baixar aqui"))
                                    }
                                } else if (p.moduleId in setOf("music-studio", "stickers", "video-studio", "image-editor")) {
                                    TextButton(onClick = { abrirProjeto(p.moduleId, p.projectId) }) {
                                        Text(traduz("Abrir"))
                                    }
                                }
                                TextButton(enabled = !sincronizando, onClick = { excluindo = p }) {
                                    Text(traduz("Excluir"))
                                }
                            }
                        }
                    }
                }
            }

            excluindo?.let { alvo ->
                DialogoDeExclusao(
                    projeto = alvo,
                    soDesteAparelho = {
                        excluindo = null
                        status = if (store.removeFromDevice(alvo.projectId)) {
                            traduz("\"{0}\" saiu deste aparelho e continua guardado no SLT Cloud.", alvo.title)
                        } else {
                            traduz("\"{0}\" ainda tem alterações sem enviar. Sincronize antes de tirar só deste aparelho.", alvo.title)
                        }
                        recarregar()
                    },
                    doSltCloud = {
                        excluindo = null
                        store.moveToTrash(alvo.projectId)
                        status = traduz("\"{0}\" foi para a Lixeira do SLT Cloud (90 dias) e sai de todos os aparelhos na próxima sincronização.", alvo.title)
                        recarregar()
                        if (session != null) ServicoDeCloudSync.iniciarSincronizacao(context)
                    },
                    cancelar = { excluindo = null },
                )
            }

            if (etapaExclusaoConta == "aviso") {
                AlertDialog(
                    onDismissRequest = {
                        if (!enviandoExclusaoConta) {
                            etapaExclusaoConta = "fechado"
                            erroExclusaoConta = null
                        }
                    },
                    title = { Text(traduz("Tem certeza?")) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                traduz("Sua conta do SLT Cloud Sync e todos os dados sincronizados serão apagados. Você tem 30 dias para desfazer a exclusão. Depois desse prazo, tudo será apagado definitivamente e não poderá ser recuperado."),
                            )
                            erroExclusaoConta?.let { msg ->
                                Text(traduzNumerada(msg), color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                            }
                        }
                    },
                    confirmButton = {
                        Button(
                            enabled = !enviandoExclusaoConta,
                            onClick = {
                                scope.launch {
                                    enviandoExclusaoConta = true
                                    erroExclusaoConta = null
                                    try {
                                        withContext(Dispatchers.IO) { store.requestAccountDeletion() }
                                        codigoExclusaoConta = ""
                                        etapaExclusaoConta = "codigo"
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        erroExclusaoConta = e.message ?: "Não foi possível enviar o código."
                                    } finally {
                                        enviandoExclusaoConta = false
                                    }
                                }
                            },
                        ) {
                            Text(if (enviandoExclusaoConta) traduz("Enviando…") else traduz("Continuar"))
                        }
                    },
                    dismissButton = {
                        TextButton(
                            enabled = !enviandoExclusaoConta,
                            onClick = {
                                etapaExclusaoConta = "fechado"
                                erroExclusaoConta = null
                            },
                        ) {
                            Text(traduz("Cancelar"))
                        }
                    },
                )
            }

            if (etapaExclusaoConta == "codigo") {
                AlertDialog(
                    onDismissRequest = {
                        if (!enviandoExclusaoConta) {
                            etapaExclusaoConta = "fechado"
                            erroExclusaoConta = null
                        }
                    },
                    title = { Text(traduz("Digite o código de confirmação")) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                traduz("Enviamos um código de 8 caracteres para o e-mail da sua conta Google ({0}). Ele vale por 15 minutos.", session?.emailMasked ?: "***"),
                                fontSize = 13.sp,
                            )
                            OutlinedTextField(
                                value = codigoExclusaoConta,
                                onValueChange = { codigoExclusaoConta = it.uppercase().take(12) },
                                label = { Text(traduz("Código de 8 caracteres")) },
                                placeholder = { Text("Ex.: A7K9M2P4") },
                                singleLine = true,
                                enabled = !enviandoExclusaoConta,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            erroExclusaoConta?.let { msg ->
                                Text(traduzNumerada(msg), color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                            }
                            TextButton(
                                enabled = !enviandoExclusaoConta,
                                onClick = {
                                    scope.launch {
                                        enviandoExclusaoConta = true
                                        erroExclusaoConta = null
                                        try {
                                            withContext(Dispatchers.IO) { store.requestAccountDeletion() }
                                            erroExclusaoConta = "Um novo código de 8 caracteres foi enviado para o seu e-mail."
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            erroExclusaoConta = e.message ?: "Não foi possível enviar um novo código."
                                        } finally {
                                            enviandoExclusaoConta = false
                                        }
                                    }
                                },
                            ) {
                                Text(traduz("Pedir novo código"))
                            }
                        }
                    },
                    confirmButton = {
                        Button(
                            enabled = !enviandoExclusaoConta && codigoExclusaoConta.replace(Regex("[\\s-]+"), "").length == 8,
                            onClick = {
                                scope.launch {
                                    enviandoExclusaoConta = true
                                    erroExclusaoConta = null
                                    try {
                                        val res = withContext(Dispatchers.IO) { store.confirmAccountDeletion(codigoExclusaoConta) }
                                        val dataFinal = res.scheduledDateLabel.ifBlank { formatarDataPtBr(res.deletionScheduledFor) }
                                        etapaExclusaoConta = "fechado"
                                        codigoExclusaoConta = ""
                                        quota = null
                                        recarregar()
                                        status = traduz("Sua conta do SLT Cloud Sync será apagada definitivamente em {0}. Até lá, você pode desfazer a exclusão em /cloud-sync ou no app.", dataFinal)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        erroExclusaoConta = e.message ?: "Código incorreto ou vencido."
                                    } finally {
                                        enviandoExclusaoConta = false
                                    }
                                }
                            },
                        ) {
                            Text(if (enviandoExclusaoConta) traduz("Confirmando…") else traduz("Confirmar exclusão"))
                        }
                    },
                    dismissButton = {
                        TextButton(
                            enabled = !enviandoExclusaoConta,
                            onClick = {
                                etapaExclusaoConta = "fechado"
                                erroExclusaoConta = null
                            },
                        ) {
                            Text(traduz("Cancelar"))
                        }
                    },
                )
            }

            // 5. Lixeira 90 dias
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, Cores.borda),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(traduz("Lixeira · 90 dias ({0})", trash.size.toString()), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    if (trash.isEmpty()) {
                        Text(traduz("A lixeira está vazia."), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        trash.forEach { item ->
                            val dias = ((item.purgeAfterMs - System.currentTimeMillis()).coerceAtLeast(0L) / (24L * 3600L * 1000L)).toInt()
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(item.title, fontWeight = FontWeight.Medium)
                                    Text(traduz("{0} · {1}d restantes", item.moduleId, dias), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                TextButton(onClick = { store.restoreFromTrash(item.projectId); recarregar() }) {
                                    Text(traduz("Restaurar"))
                                }
                                TextButton(onClick = { store.purgeFromTrash(item.projectId); recarregar() }) {
                                    Text(traduz("Apagar"))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Pergunta onde excluir: só deste aparelho (a nuvem e os outros aparelhos continuam com o projeto) ou do
 * SLT Cloud também (Lixeira de 90 dias, some de todos os aparelhos).
 */
@Composable
private fun DialogoDeExclusao(
    projeto: AndroidCloudProject,
    soDesteAparelho: () -> Unit,
    doSltCloud: () -> Unit,
    cancelar: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = cancelar,
        title = { Text(traduz("Excluir \"{0}\"?", projeto.title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    !projeto.onDevice -> Text(traduz("Este projeto já não está neste aparelho; só existe no SLT Cloud."))
                    projeto.inCloud -> Text(
                        traduz("Só deste aparelho: apaga a cópia daqui e mantém o projeto no SLT Cloud e nos outros aparelhos. Você pode baixar de novo depois."),
                    )
                    else -> Text(traduz("Este projeto ainda não foi enviado ao SLT Cloud: ele existe só neste aparelho."))
                }
                Text(traduz("Do SLT Cloud também: vai para a Lixeira por 90 dias e sai de todos os aparelhos. Dá para restaurar nesse prazo."))
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                if (projeto.onDevice && projeto.inCloud) {
                    TextButton(onClick = soDesteAparelho) { Text(traduz("Só deste aparelho")) }
                }
                TextButton(onClick = doSltCloud) {
                    Text(traduz(if (projeto.onDevice && !projeto.inCloud) "Mover para a Lixeira" else "Do SLT Cloud também"))
                }
                TextButton(onClick = cancelar) { Text(traduz("Cancelar")) }
            }
        },
    )
}

/**
 * Linha discreta para os estúdios: mostra o envio ao SLT Cloud em segundo plano (salvamento "a cada alteração")
 * sem bloquear a edição. Some quando não há nada sendo sincronizado.
 */
@Composable
fun IndicadorDoSltCloud(modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier) {
    val rodando by AndroidCloudSyncStore.isRunning.collectAsState()
    val progresso by AndroidCloudSyncStore.liveProgress.collectAsState()
    if (!rodando) return
    val p = progresso
    val texto = if (p != null && p.totalBytes > 0L) {
        traduz("☁ SLT Cloud em segundo plano: {0} · {1}%", traduz(p.phase).lowercase(), p.percent.toInt().coerceIn(0, 100))
    } else {
        traduz("☁ SLT Cloud sincronizando em segundo plano…")
    }
    Column(modifier.fillMaxWidth()) {
        Text(traduz(texto), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (p != null && p.totalBytes > 0L) {
            LinearProgressIndicator(progress = { (p.percent / 100f).coerceIn(0f, 1f) }, modifier = androidx.compose.ui.Modifier.fillMaxWidth())
        }
    }
}
