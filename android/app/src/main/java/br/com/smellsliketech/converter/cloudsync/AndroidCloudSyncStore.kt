package br.com.smellsliketech.converter.cloudsync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import br.com.smellsliketech.converter.estudio.Criacao
import br.com.smellsliketech.converter.estudio.Projeto
import br.com.smellsliketech.converter.figurinhas.Pacotes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class AndroidCloudSession(
    val sessionToken: String,
    val accountId: String,
    val deviceId: String,
    val emailMasked: String,
    val driveNamespace: String,
    val generation: Int,
    val maintenanceEnabled: Boolean,
    val grantStatus: String,
    val deletionPending: Boolean = false,
    val deletionRequestedAt: Long? = null,
    val deletionScheduledFor: Long? = null,
)

data class AndroidDeletionRequestResult(
    val sent: Boolean,
    val emailMasked: String,
    val expiresAt: Long,
    val maxAttempts: Int,
)

data class AndroidDeletionConfirmResult(
    val deletionPending: Boolean,
    val deletionRequestedAt: Long,
    val deletionScheduledFor: Long,
    val scheduledDateLabel: String,
)

data class AndroidCloudProject(
    val projectId: String,
    val moduleId: String,
    val title: String,
    val lifecycle: String,
    val syncState: String,
    val headRevisionId: String?,
    val updatedAt: String,
    val estimatedBytes: Long,
    /** `false` quando o projeto foi tirado só deste aparelho e continua guardado no SLT Cloud. */
    val onDevice: Boolean = true,
) {
    /** Já tem revisão confirmada na nuvem (excluir "só deste aparelho" não perde nada). */
    val inCloud: Boolean get() = !headRevisionId.isNullOrEmpty() && syncState in setOf("synced", "remoteOnly")
}

data class AndroidCloudTrashItem(
    val projectId: String,
    val moduleId: String,
    val title: String,
    val deletedAtMs: Long,
    val purgeAfterMs: Long,
    val lifecycle: String,
    val estimatedBytes: Long,
)

data class AndroidCloudQuota(
    val available: Boolean,
    val usageBytes: Long?,
    val limitBytes: Long?,
)

data class AndroidAutoBackupConfig(
    val schedule: String = "on_open", // "manual" | "on_open" | "daily" | "weekly" | "on_change"
    val wifiOnly: Boolean = true,
    val lastSyncAtMs: Long = 0L,
    val lastBackupAtMs: Long = 0L,
)

data class AndroidSyncResult(
    val pushedProjects: Int,
    val pulledProjects: Int,
    val remoteCursor: Long,
    val quota: AndroidCloudQuota?,
    val cleanedDuplicates: Int = 0,
)

data class AndroidCloudBackupResult(
    val pushedProjects: Int,
    val pulledProjects: Int,
    val totalActiveProjects: Int,
    val quota: AndroidCloudQuota?,
    val cleanedDuplicates: Int = 0,
)

data class AndroidSyncProgress(
    val phase: String,
    val detail: String,
    val percent: Float,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val etaSeconds: Long?,
    val bytesPerSecond: Double?,
    val isActive: Boolean,
)

data class AndroidSyncEvent(
    val id: Long,
    val success: Boolean,
    val message: String,
    val quota: AndroidCloudQuota? = null,
)

private class AndroidSpeedTracker {
    private val samples = ArrayDeque<Pair<Long, Long>>() // (timestampMs, cumulativeBytes)
    private var startMs = System.currentTimeMillis()

    fun reset() {
        samples.clear()
        startMs = System.currentTimeMillis()
    }

    fun compute(cumulativeBytes: Long, totalBytes: Long): Pair<Double?, Long?> {
        val now = System.currentTimeMillis()
        if (cumulativeBytes <= 0L) return null to null
        samples.addLast(now to cumulativeBytes)
        while (samples.size > 2 && now - samples.first().first > 6_000L) {
            samples.removeFirst()
        }
        val first = samples.first()
        val windowSec = (now - first.first) / 1000.0
        val totalSec = (now - startMs) / 1000.0
        val bps = when {
            windowSec >= 0.8 && cumulativeBytes > first.second -> (cumulativeBytes - first.second) / windowSec
            totalSec >= 0.4 -> cumulativeBytes / totalSec
            else -> return null to null
        }
        if (bps <= 1.0) return null to null
        val eta = if (totalBytes > cumulativeBytes) kotlin.math.ceil((totalBytes - cumulativeBytes) / bps).toLong() else 0L
        return bps to eta
    }
}

/**
 * Armazenamento cifrado no Android Keystore (AES-256-GCM) para sessão SLT Cloud Sync.
 * Jamais persiste refresh tokens do Google nem tokens SLT em texto plano.
 */
object AndroidKeystoreVault {
    private const val KEY_ALIAS = "slt_cloud_sync_session_key_v1"

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain)
        return ByteArray(1 + iv.size + ct.size).apply {
            this[0] = iv.size.toByte()
            iv.copyInto(this, 1)
            ct.copyInto(this, 1 + iv.size)
        }
    }

    fun decrypt(blob: ByteArray): ByteArray {
        val ivLen = blob[0].toInt() and 0xFF
        val iv = blob.copyOfRange(1, 1 + ivLen)
        val ct = blob.copyOfRange(1 + ivLen, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(ct)
    }
}

/**
 * Motor local-first + OAuth PKCE + Lixeira 90d + Backup portátil `.sltbackup` para Android.
 */
class AndroidCloudSyncStore internal constructor(
    private val filesRoot: File,
    private val apiBase: String = "https://converter.smellsliketech.com.br",
) {
    constructor(
        context: Context,
        apiBase: String = "https://converter.smellsliketech.com.br",
    ) : this(context.filesDir, apiBase)
    companion object {
        private val syncLock = ReentrantLock()
        private val cancelFlag = AtomicBoolean(false)
        private val eventSeq = AtomicLong(0L)
        private val fileHashLock = Any()
        @Volatile private var fileHashCache: MutableMap<String, String>? = null
        @Volatile private var fileHashDirty = false
        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
        private val _liveProgress = MutableStateFlow<AndroidSyncProgress?>(null)
        val liveProgress: StateFlow<AndroidSyncProgress?> = _liveProgress.asStateFlow()
        private val _lastEvent = MutableStateFlow<AndroidSyncEvent?>(null)
        val lastEvent: StateFlow<AndroidSyncEvent?> = _lastEvent.asStateFlow()

        fun isSyncActive(): Boolean = _isRunning.value

        fun requestCancel() {
            cancelFlag.set(true)
        }

        fun emitCompletionEvent(success: Boolean, message: String, quota: AndroidCloudQuota? = null) {
            _lastEvent.value = AndroidSyncEvent(eventSeq.incrementAndGet(), success, message, quota)
        }

        fun normalizePlatformSuffix(platform: String?): String = when (platform?.trim()?.lowercase()) {
            "android" -> "android"
            "windows", "desktop", "pc" -> "desktop"
            "web", "pwa", "browser" -> "web"
            else -> "copia"
        }

        fun buildPlatformSuffixTitle(
            baseTitle: String?,
            platform: String?,
            existingTitles: Collection<String> = emptyList(),
        ): String {
            val suffix = normalizePlatformSuffix(platform)
            val raw = baseTitle?.trim().orEmpty().ifEmpty { "Projeto" }
            val taken = existingTitles.mapNotNull { it.trim().lowercase().takeIf(String::isNotEmpty) }.toSet()
            val stripped = raw.replace(Regex("-${Regex.escape(suffix)}(?:-\\d+)?$", RegexOption.IGNORE_CASE), "").trim().ifEmpty { raw }
            val first = "$stripped-$suffix"
            if (first.lowercase() !in taken) return first
            var n = 2
            while ("$first-$n".lowercase() in taken) n++
            return "$first-$n"
        }

        fun applyTitleToStateJson(moduleId: String, stateBytes: ByteArray, newProjectId: String, newTitle: String): ByteArray =
            runCatching {
                val obj = JSONObject(String(stateBytes, Charsets.UTF_8))
                when (moduleId) {
                    "music-studio" -> {
                        obj.put("id", newProjectId)
                        obj.put("titulo", newTitle)
                    }
                    "video-studio" -> {
                        obj.put("title", newTitle)
                    }
                    "image-editor" -> {
                        obj.put("documentId", newProjectId)
                        obj.put("title", newTitle)
                        obj.optJSONObject("manifest")?.apply {
                            put("documentId", newProjectId)
                            put("title", newTitle)
                        }
                    }
                    "stickers" -> {
                        obj.put("packId", newProjectId.removePrefix("sticker-"))
                        obj.optJSONObject("pacote")?.put("nome", newTitle)
                    }
                    else -> {
                        if (obj.has("titulo")) obj.put("titulo", newTitle) else obj.put("title", newTitle)
                    }
                }
                CanonicalJson.serialize(obj).toByteArray(Charsets.UTF_8)
            }.getOrDefault(stateBytes)

        private fun checkCancelled() {
            if (cancelFlag.get()) throw CancellationException("Sincronização cancelada pelo usuário.")
        }

        private fun reportProgress(
            phase: String,
            detail: String,
            percent: Float,
            bytesTransferred: Long,
            totalBytes: Long,
            speed: AndroidSpeedTracker? = null,
            isActive: Boolean = true,
        ) {
            val (bps, eta) = if (isActive && speed != null && totalBytes > 0L) {
                speed.compute(bytesTransferred, totalBytes)
            } else {
                null to null
            }
            val clampedPct = if (totalBytes > 0L && bytesTransferred < totalBytes) {
                percent.coerceIn(0f, 99.9f)
            } else {
                percent.coerceIn(0f, 100f)
            }
            val snap = AndroidSyncProgress(
                phase = phase,
                detail = detail,
                percent = clampedPct,
                bytesTransferred = bytesTransferred,
                totalBytes = totalBytes,
                etaSeconds = eta,
                bytesPerSecond = bps,
                isActive = isActive,
            )
            _liveProgress.value = if (isActive) snap else null
        }
    }
    private val rootDir = File(filesRoot, "cloud-sync").apply { mkdirs() }
    private val blobsDir = File(rootDir, "blobs").apply { mkdirs() }
    private val catalogFile = File(rootDir, "catalog.json")
    private val diskStateFile = File(rootDir, "disk-state.json")
    private val fileHashFile = File(rootDir, "file-hashes.json")
    private val configFile = File(rootDir, "config.json")
    private val sessionFile = File(rootDir, "session.enc")
    private val pendingVerifierFile = File(rootDir, "pending_pkce.enc")
    private val rng = SecureRandom()

    @Volatile
    private var cachedGoogleToken: String? = null

    @Volatile
    private var cachedGoogleTokenExpiresAtMs: Long = 0L

    fun loadAutoBackupConfig(): AndroidAutoBackupConfig {
        if (!configFile.exists()) return AndroidAutoBackupConfig()
        return try {
            val o = JSONObject(configFile.readText(Charsets.UTF_8))
            AndroidAutoBackupConfig(
                schedule = o.optString("schedule", "on_open"),
                wifiOnly = o.optBoolean("wifiOnly", true),
                lastSyncAtMs = o.optLong("lastSyncAtMs", 0L),
                lastBackupAtMs = o.optLong("lastBackupAtMs", 0L),
            )
        } catch (_: Exception) {
            AndroidAutoBackupConfig()
        }
    }

    fun saveAutoBackupConfig(cfg: AndroidAutoBackupConfig) {
        val o = JSONObject()
            .put("schedule", cfg.schedule)
            .put("wifiOnly", cfg.wifiOnly)
            .put("lastSyncAtMs", cfg.lastSyncAtMs)
            .put("lastBackupAtMs", cfg.lastBackupAtMs)
        atomicWrite(configFile, o.toString().toByteArray(Charsets.UTF_8))
    }

    @Volatile
    var currentSession: AndroidCloudSession? = loadSession()
        private set

    private fun atomicWrite(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, "${target.name}.${UUID.randomUUID()}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }

    private fun loadSession(): AndroidCloudSession? {
        if (!sessionFile.exists()) return null
        return try {
            val raw = String(AndroidKeystoreVault.decrypt(sessionFile.readBytes()), Charsets.UTF_8)
            val o = JSONObject(raw)
            AndroidCloudSession(
                sessionToken = o.getString("sessionToken"),
                accountId = o.getString("accountId"),
                deviceId = o.getString("deviceId"),
                emailMasked = o.optString("emailMasked", "***"),
                driveNamespace = o.optString("driveNamespace", CloudSyncConstants.DRIVE_NAMESPACE_PROD),
                generation = o.optInt("generation", 1),
                maintenanceEnabled = o.optBoolean("maintenanceEnabled", false),
                grantStatus = o.optString("grantStatus", "active"),
                deletionPending = o.optBoolean("deletionPending", false),
                deletionRequestedAt = if (o.has("deletionRequestedAt") && !o.isNull("deletionRequestedAt")) o.optLong("deletionRequestedAt") else null,
                deletionScheduledFor = if (o.has("deletionScheduledFor") && !o.isNull("deletionScheduledFor")) o.optLong("deletionScheduledFor") else null,
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun saveSession(sess: AndroidCloudSession?) {
        currentSession = sess
        if (sess == null) {
            sessionFile.delete()
            return
        }
        val o = JSONObject()
            .put("sessionToken", sess.sessionToken)
            .put("accountId", sess.accountId)
            .put("deviceId", sess.deviceId)
            .put("emailMasked", sess.emailMasked)
            .put("driveNamespace", sess.driveNamespace)
            .put("generation", sess.generation)
            .put("maintenanceEnabled", sess.maintenanceEnabled)
            .put("grantStatus", sess.grantStatus)
            .put("deletionPending", sess.deletionPending)
            .put("deletionRequestedAt", sess.deletionRequestedAt ?: JSONObject.NULL)
            .put("deletionScheduledFor", sess.deletionScheduledFor ?: JSONObject.NULL)
        atomicWrite(sessionFile, AndroidKeystoreVault.encrypt(o.toString().toByteArray(Charsets.UTF_8)))
    }

    private fun loadCatalog(): JSONObject {
        if (!catalogFile.exists()) {
            return JSONObject()
                .put("projects", JSONArray())
                .put("revisions", JSONObject())
                .put("settings", JSONArray())
                .put("trash", JSONArray())
                .put("tombstones", JSONArray())
        }
        return JSONObject(catalogFile.readText(Charsets.UTF_8))
    }

    private fun saveCatalog(cat: JSONObject) {
        atomicWrite(catalogFile, CanonicalJson.serialize(cat).toByteArray(Charsets.UTF_8))
    }

    /**
     * Inicia fluxo OAuth seguro via navegador do sistema / Custom Tab com PKCE S256 + App Link HTTPS.
     */
    fun buildOAuthStartUrl(): String {
        val verifierBytes = ByteArray(48).also { rng.nextBytes(it) }
        val verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(verifierBytes)
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.UTF_8)),
        )
        atomicWrite(pendingVerifierFile, AndroidKeystoreVault.encrypt(verifier.toByteArray(Charsets.UTF_8)))
        val callback = URLEncoder.encode("$apiBase/cloud-sync/callback", "UTF-8")
        return "$apiBase/api/cloud-sync/v1/auth/start?platform=android&challenge=$challenge&callback=$callback&consent=1"
    }

    /**
     * Conclui pareamento após retorno do App Link HTTPS com `ticket` de uso único + prova PKCE.
     */
    fun exchangeDeviceTicket(ticket: String): AndroidCloudSession {
        if (!pendingVerifierFile.exists()) error("Desafio PKCE ausente; reinicie o login.")
        val verifier = String(AndroidKeystoreVault.decrypt(pendingVerifierFile.readBytes()), Charsets.UTF_8)
        pendingVerifierFile.delete()

        val conn = (URL("$apiBase/api/cloud-sync/v1/auth/device/exchange").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            connectTimeout = 15_000
            readTimeout = 20_000
        }
        val payload = JSONObject()
            .put("ticket", ticket)
            .put("codeVerifier", verifier)
            .put("label", "Android · ${android.os.Build.MODEL}")
            .put("appVersion", "1.0.40")
            .toString()
        conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
        if (conn.responseCode !in 200..299) error("Falha na troca do ticket (HTTP ${conn.responseCode}).")
        val res = JSONObject(conn.inputStream.bufferedReader().readText())
        val initial = AndroidCloudSession(
            sessionToken = res.getString("sessionToken"),
            accountId = res.getString("accountId"),
            deviceId = res.getString("deviceId"),
            emailMasked = res.optString("emailMasked", "").ifBlank { "***" },
            driveNamespace = CloudSyncConstants.DRIVE_NAMESPACE_PROD,
            generation = 1,
            maintenanceEnabled = true,
            grantStatus = "active",
        )
        saveSession(initial)
        return runCatching { refreshSessionFromServer() }.getOrDefault(initial)
    }

    fun refreshSessionFromServer(): AndroidCloudSession {
        val cur = currentSession ?: error("Conta Google não conectada.")
        val conn = (URL("$apiBase/api/cloud-sync/v1/session").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer ${cur.sessionToken}")
            connectTimeout = 15_000
            readTimeout = 20_000
        }
        if (conn.responseCode !in 200..299) error("Sessão indisponível (HTTP ${conn.responseCode}).")
        val res = JSONObject(conn.inputStream.bufferedReader().readText())
        val updated = cur.copy(
            emailMasked = res.optString("emailMasked", cur.emailMasked).ifBlank { cur.emailMasked },
            driveNamespace = res.optString("driveNamespace", cur.driveNamespace).ifBlank { cur.driveNamespace },
            generation = res.optInt("generation", cur.generation),
            maintenanceEnabled = res.optBoolean("maintenanceEnabled", cur.maintenanceEnabled),
            grantStatus = res.optString("grantStatus", cur.grantStatus).ifBlank { cur.grantStatus },
            deletionPending = res.optBoolean("deletionPending", false),
            deletionRequestedAt = if (res.has("deletionRequestedAt") && !res.isNull("deletionRequestedAt")) res.optLong("deletionRequestedAt") else null,
            deletionScheduledFor = if (res.has("deletionScheduledFor") && !res.isNull("deletionScheduledFor")) res.optLong("deletionScheduledFor") else null,
        )
        saveSession(updated)
        return updated
    }

    private fun readHttpResponseText(conn: HttpURLConnection): String {
        val stream = if (conn.responseCode in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
        return runCatching { stream?.bufferedReader()?.use { it.readText() }.orEmpty() }.getOrDefault("")
    }

    private fun extractApiErrorMessage(body: String, fallback: String): String =
        runCatching {
            val o = JSONObject(body)
            o.optString("message").ifBlank { o.optString("error").ifBlank { fallback } }
        }.getOrDefault(fallback)

    /**
     * Solicita o código aleatório de 8 caracteres para o e-mail da conta Google conectada.
     */
    fun requestAccountDeletion(): AndroidDeletionRequestResult {
        val cur = currentSession ?: error("Conta Google não conectada.")
        val conn = (URL("$apiBase/api/cloud-sync/v1/account/delete/request").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer ${cur.sessionToken}")
            setRequestProperty("Content-Type", "application/json")
            connectTimeout = 15_000
            readTimeout = 20_000
        }
        conn.outputStream.use { it.write("{}".toByteArray(Charsets.UTF_8)) }
        val text = readHttpResponseText(conn)
        if (conn.responseCode !in 200..299) {
            error(extractApiErrorMessage(text, "Não foi possível enviar o código de confirmação."))
        }
        val res = JSONObject(text)
        return AndroidDeletionRequestResult(
            sent = res.optBoolean("sent", true),
            emailMasked = res.optString("emailMasked", cur.emailMasked).ifBlank { cur.emailMasked },
            expiresAt = res.optLong("expiresAt", 0L),
            maxAttempts = res.optInt("maxAttempts", 5),
        )
    }

    /**
     * Confirma o código de 8 caracteres e coloca a conta do SLT Cloud Sync em exclusão pendente por 30 dias.
     */
    fun confirmAccountDeletion(code: String): AndroidDeletionConfirmResult {
        val cur = currentSession ?: error("Conta Google não conectada.")
        val conn = (URL("$apiBase/api/cloud-sync/v1/account/delete/confirm").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer ${cur.sessionToken}")
            setRequestProperty("Content-Type", "application/json")
            connectTimeout = 15_000
            readTimeout = 20_000
        }
        val payload = JSONObject().put("code", code).toString()
        conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
        val text = readHttpResponseText(conn)
        if (conn.responseCode !in 200..299) {
            error(extractApiErrorMessage(text, "Código incorreto ou vencido."))
        }
        val res = JSONObject(text)
        val reqAt = res.optLong("deletionRequestedAt", System.currentTimeMillis())
        val schedFor = res.optLong("deletionScheduledFor", 0L)
        val label = res.optString("scheduledDateLabel", "")
        requestCancel()
        cachedGoogleToken = null
        cachedGoogleTokenExpiresAtMs = 0L
        saveSession(
            cur.copy(
                deletionPending = true,
                deletionRequestedAt = reqAt,
                deletionScheduledFor = schedFor,
            ),
        )
        return AndroidDeletionConfirmResult(
            deletionPending = true,
            deletionRequestedAt = reqAt,
            deletionScheduledFor = schedFor,
            scheduledDateLabel = label,
        )
    }

    /**
     * Desfaz a exclusão pendente dentro dos 30 dias e reativa a sincronização.
     */
    fun cancelAccountDeletion(): Boolean {
        val cur = currentSession ?: error("Conta Google não conectada.")
        val conn = (URL("$apiBase/api/cloud-sync/v1/account/delete/cancel").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer ${cur.sessionToken}")
            setRequestProperty("Content-Type", "application/json")
            connectTimeout = 15_000
            readTimeout = 20_000
        }
        conn.outputStream.use { it.write("{}".toByteArray(Charsets.UTF_8)) }
        val text = readHttpResponseText(conn)
        if (conn.responseCode !in 200..299) {
            error(extractApiErrorMessage(text, "Não foi possível desfazer a exclusão."))
        }
        val res = JSONObject(text)
        saveSession(
            cur.copy(
                deletionPending = false,
                deletionRequestedAt = null,
                deletionScheduledFor = null,
            ),
        )
        return res.optBoolean("cancelled", true)
    }

    fun getGoogleAccessToken(forceRefresh: Boolean = false): String {
        val cur = currentSession ?: error("Conta Google não conectada.")
        val now = System.currentTimeMillis()
        val cached = cachedGoogleToken
        if (!forceRefresh && !cached.isNullOrEmpty() && now < cachedGoogleTokenExpiresAtMs - 60_000L) {
            return cached
        }
        val conn = (URL("$apiBase/api/cloud-sync/v1/auth/access-token").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer ${cur.sessionToken}")
            setRequestProperty("Content-Type", "application/json")
            connectTimeout = 15_000
            readTimeout = 20_000
        }
        conn.outputStream.use { it.write("{}".toByteArray(Charsets.UTF_8)) }
        if (conn.responseCode !in 200..299) error("Não foi possível renovar token Google (HTTP ${conn.responseCode}).")
        val res = JSONObject(conn.inputStream.bufferedReader().readText())
        val token = res.getString("accessToken")
        val expiresInSec = res.optLong("expiresIn", 3000L)
        cachedGoogleToken = token
        cachedGoogleTokenExpiresAtMs = now + expiresInSec * 1000L
        return token
    }

    fun fetchDriveQuota(): AndroidCloudQuota {
        val token = getGoogleAccessToken()
        val conn = (URL("https://www.googleapis.com/drive/v3/about?fields=storageQuota").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
            connectTimeout = 15_000
            readTimeout = 20_000
        }
        if (conn.responseCode !in 200..299) return AndroidCloudQuota(false, null, null)
        val res = JSONObject(conn.inputStream.bufferedReader().readText())
        val sq = res.optJSONObject("storageQuota") ?: return AndroidCloudQuota(false, null, null)
        val usage = sq.optString("usage", "").toLongOrNull()
        val limit = sq.optString("limit", "").toLongOrNull()
        return AndroidCloudQuota(true, usage, limit)
    }

    private fun uploadDriveObject(
        preallocatedFileId: String?,
        name: String,
        mimeType: String,
        contentBytes: ByteArray,
        appProperties: JSONObject,
    ): String {
        val token = getGoogleAccessToken()
        val meta = JSONObject()
            .put("name", name)
            .put("parents", JSONArray().put("appDataFolder"))
            .put("appProperties", appProperties)
        if (!preallocatedFileId.isNullOrEmpty()) meta.put("id", preallocatedFileId)
        val metaJson = meta.toString()

        if (contentBytes.size <= 256 * 1024) {
            val boundary = "slt_cloud_${UUID.randomUUID().toString().replace("-", "")}"
            val header = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$metaJson\r\n--$boundary\r\nContent-Type: $mimeType\r\n\r\n"
            val footer = "\r\n--$boundary--\r\n"
            val body = header.toByteArray(Charsets.UTF_8) + contentBytes + footer.toByteArray(Charsets.UTF_8)
            val conn = (URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
                connectTimeout = 20_000
                readTimeout = 60_000
            }
            conn.outputStream.use { it.write(body) }
            if (conn.responseCode !in 200..299) error("Falha ao enviar objeto ao Google Drive (HTTP ${conn.responseCode}).")
            val res = JSONObject(conn.inputStream.bufferedReader().readText())
            return res.getString("id")
        }

        // Upload resumable em blocos de 2 MiB para arquivos grandes (stems WAV, etc.)
        val initConn = (URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("X-Upload-Content-Type", mimeType)
            setRequestProperty("X-Upload-Content-Length", contentBytes.size.toString())
            connectTimeout = 20_000
            readTimeout = 30_000
        }
        initConn.outputStream.use { it.write(metaJson.toByteArray(Charsets.UTF_8)) }
        if (initConn.responseCode !in 200..299) error("Falha ao iniciar upload resumable (HTTP ${initConn.responseCode}).")
        val sessionUri = initConn.getHeaderField("Location") ?: error("Google Drive não retornou Location de upload resumable.")

        val chunkSize = 2 * 1024 * 1024
        var offset = 0
        while (offset < contentBytes.size) {
            val len = minOf(chunkSize, contentBytes.size - offset)
            val putConn = (URL(sessionUri).openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                doOutput = true
                setFixedLengthStreamingMode(len)
                setRequestProperty("Content-Type", mimeType)
                setRequestProperty("Content-Range", "bytes $offset-${offset + len - 1}/${contentBytes.size}")
                connectTimeout = 20_000
                readTimeout = 90_000
            }
            putConn.outputStream.use { it.write(contentBytes, offset, len) }
            val code = putConn.responseCode
            if (code == 308) {
                offset += len
                continue
            }
            if (code !in 200..299) error("Falha no bloco de upload resumable (HTTP $code).")
            val res = JSONObject(putConn.inputStream.bufferedReader().readText())
            return res.getString("id")
        }
        error("Upload resumable encerrado sem confirmação do Drive.")
    }

    private fun downloadDriveFile(driveFileId: String, expectedSha256: String? = null): ByteArray {
        val token = getGoogleAccessToken()
        val encoded = URLEncoder.encode(driveFileId, "UTF-8")
        val conn = (URL("https://www.googleapis.com/drive/v3/files/$encoded?alt=media").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
            connectTimeout = 20_000
            readTimeout = 90_000
        }
        if (conn.responseCode !in 200..299) error("Falha ao baixar objeto do Google Drive (HTTP ${conn.responseCode}).")
        val bytes = conn.inputStream.use { it.readBytes() }
        if (!expectedSha256.isNullOrEmpty()) {
            val actual = CanonicalJson.sha256Hex(bytes)
            if (!actual.equals(expectedSha256, ignoreCase = true)) {
                error("SHA-256 divergente ao baixar blob ${expectedSha256.take(12)}.")
            }
        }
        return bytes
    }

    private fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65536)
        FileInputStream(file).use { fis ->
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ---- Cache de SHA-256 por arquivo (caminho + tamanho + data) ----
    // Numa alteração pequena (volume, efeito, corte) só o projeto.json muda: as mídias continuam com o mesmo
    // tamanho e data, então o hash delas vem daqui e nada é relido. Só arquivos novos ou alterados (uma
    // separação de faixas, uma restauração) passam pelo SHA-256 em streaming.

    private fun fileSignature(file: File): String = "${file.length()}:${file.lastModified()}"

    private fun loadFileHashesLocked(): MutableMap<String, String> {
        fileHashCache?.let { return it }
        val map = mutableMapOf<String, String>()
        runCatching {
            if (fileHashFile.isFile) {
                val o = JSONObject(fileHashFile.readText(Charsets.UTF_8))
                for (k in o.keys()) map[k] = o.optString(k)
            }
        }
        fileHashCache = map
        return map
    }

    private fun cachedSha256(file: File): String {
        val key = file.absolutePath
        val sig = fileSignature(file)
        synchronized(fileHashLock) {
            loadFileHashesLocked()[key]?.let { v ->
                val cut = v.lastIndexOf(':')
                if (cut > 0 && v.substring(0, cut) == sig) return v.substring(cut + 1)
            }
        }
        val sha = sha256File(file)
        rememberFileSha(file, sha)
        return sha
    }

    private fun rememberFileSha(file: File, sha: String) {
        synchronized(fileHashLock) {
            loadFileHashesLocked()[file.absolutePath] = "${fileSignature(file)}:${sha.lowercase()}"
            fileHashDirty = true
        }
    }

    private fun flushFileHashes() {
        synchronized(fileHashLock) {
            if (!fileHashDirty) return
            val map = loadFileHashesLocked()
            if (map.size > 4000) map.keys.toList().forEach { if (!File(it).isFile) map.remove(it) }
            val o = JSONObject()
            for ((k, v) in map) o.put(k, v)
            runCatching { atomicWrite(fileHashFile, o.toString().toByteArray(Charsets.UTF_8)) }
            fileHashDirty = false
        }
    }

    private fun copyFileAtomic(src: File, target: File) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileInputStream(src).use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
                    output.fd.sync()
                }
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            // Mídia gravada a partir de um blob (nome = SHA-256): o hash já é conhecido.
            if (src.parentFile?.absolutePath == blobsDir.absolutePath && src.name.matches(Regex("^[0-9a-fA-F]{64}$"))) {
                rememberFileSha(target, src.name)
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    fun getBlobFile(sha256: String): File? {
        val f = File(blobsDir, sha256)
        return if (f.exists()) f else null
    }

    fun putBlobFromFile(source: File, knownSha: String? = null): Pair<String, Long> {
        val sha = (knownSha ?: sha256File(source)).lowercase()
        val len = source.length()
        val target = File(blobsDir, sha)
        if (!target.exists()) copyFileAtomic(source, target)
        return sha to len
    }

    private fun uploadDriveFile(
        preallocatedFileId: String?,
        name: String,
        mimeType: String,
        file: File,
        appProperties: JSONObject,
        onBytesSent: ((Long) -> Unit)? = null,
    ): String {
        val totalLen = file.length()
        if (totalLen <= 256 * 1024) {
            val id = uploadDriveObject(preallocatedFileId, name, mimeType, file.readBytes(), appProperties)
            onBytesSent?.invoke(totalLen)
            return id
        }

        val token = getGoogleAccessToken()
        val meta = JSONObject()
            .put("name", name)
            .put("parents", JSONArray().put("appDataFolder"))
            .put("appProperties", appProperties)
        if (!preallocatedFileId.isNullOrEmpty()) meta.put("id", preallocatedFileId)
        val metaJson = meta.toString()

        val initConn = (URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("X-Upload-Content-Type", mimeType)
            setRequestProperty("X-Upload-Content-Length", totalLen.toString())
            connectTimeout = 20_000
            readTimeout = 30_000
        }
        initConn.outputStream.use { it.write(metaJson.toByteArray(Charsets.UTF_8)) }
        if (initConn.responseCode !in 200..299) error("Falha ao iniciar upload resumable (HTTP ${initConn.responseCode}).")
        val sessionUri = initConn.getHeaderField("Location") ?: error("Google Drive não retornou Location de upload resumable.")

        val chunkSize = 2 * 1024 * 1024
        val buf = ByteArray(chunkSize)
        var offset = 0L
        FileInputStream(file).use { fis ->
            while (offset < totalLen) {
                checkCancelled()
                val toRead = minOf(chunkSize.toLong(), totalLen - offset).toInt()
                var read = 0
                while (read < toRead) {
                    val n = fis.read(buf, read, toRead - read)
                    if (n <= 0) break
                    read += n
                }
                if (read <= 0) break
                val putConn = (URL(sessionUri).openConnection() as HttpURLConnection).apply {
                    requestMethod = "PUT"
                    doOutput = true
                    setFixedLengthStreamingMode(read)
                    setRequestProperty("Content-Type", mimeType)
                    setRequestProperty("Content-Range", "bytes $offset-${offset + read - 1}/$totalLen")
                    connectTimeout = 20_000
                    readTimeout = 90_000
                }
                putConn.outputStream.use { it.write(buf, 0, read) }
                val code = putConn.responseCode
                if (code == 308) {
                    offset += read
                    onBytesSent?.invoke(read.toLong())
                    continue
                }
                if (code !in 200..299) error("Falha no bloco de upload resumable (HTTP $code).")
                onBytesSent?.invoke(read.toLong())
                val res = JSONObject(putConn.inputStream.bufferedReader().readText())
                return res.getString("id")
            }
        }
        error("Upload resumable encerrado sem confirmação do Drive.")
    }

    private fun downloadDriveFileToBlob(
        driveFileId: String,
        expectedSha256: String,
        onBytesReceived: ((Long) -> Unit)? = null,
    ): Pair<File, Long> {
        val token = getGoogleAccessToken()
        val encoded = URLEncoder.encode(driveFileId, "UTF-8")
        val conn = (URL("https://www.googleapis.com/drive/v3/files/$encoded?alt=media").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
            connectTimeout = 20_000
            readTimeout = 90_000
        }
        if (conn.responseCode !in 200..299) error("Falha ao baixar objeto do Google Drive (HTTP ${conn.responseCode}).")
        val shaLower = expectedSha256.lowercase()
        val target = File(blobsDir, shaLower)
        val tmp = File(blobsDir, "$shaLower.${UUID.randomUUID()}.tmp")
        var total = 0L
        var pending = 0L
        try {
            val md = MessageDigest.getInstance("SHA-256")
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(65536)
                    while (true) {
                        checkCancelled()
                        val n = input.read(buf)
                        if (n <= 0) break
                        md.update(buf, 0, n)
                        output.write(buf, 0, n)
                        total += n
                        pending += n
                        if (pending >= 256 * 1024) {
                            onBytesReceived?.invoke(pending)
                            pending = 0L
                        }
                    }
                    output.fd.sync()
                }
            }
            if (pending > 0L) onBytesReceived?.invoke(pending)
            val actual = md.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(shaLower, ignoreCase = true)) {
                error("SHA-256 divergente ao baixar blob ${shaLower.take(12)}.")
            }
            if (!target.exists()) {
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            } else {
                tmp.delete()
            }
            return target to total
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    private data class AssetFileSpec(
        val file: File,
        val sha256: String,
        val originalName: String,
        val mime: String,
        val role: String,
    )

    private fun isSafeRelPath(relPath: String): Boolean {
        if (relPath.isBlank() || relPath.startsWith("/") || relPath.startsWith("\\") || relPath.contains(":") || relPath.contains("\\")) {
            return false
        }
        val segments = relPath.split("/")
        return segments.all { seg -> seg.isNotEmpty() && seg != "." && seg != ".." && seg.none { it.code < 32 } }
    }

    private fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "wav" -> "audio/wav"
        "mp3" -> "audio/mpeg"
        "m4a", "aac" -> "audio/mp4"
        "ogg", "oga", "opus" -> "audio/ogg"
        "flac" -> "audio/flac"
        "mp4" -> "video/mp4"
        "mov" -> "video/quicktime"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "jxl" -> "image/jxl"
        "json" -> "application/json"
        else -> "application/octet-stream"
    }

    private fun collectFilesRecursively(root: File, excludeTopLevel: Set<String> = emptySet()): List<Pair<String, File>> {
        val out = mutableListOf<Pair<String, File>>()
        fun walk(dir: File, prefix: String) {
            val children = dir.listFiles()?.sortedBy { it.name.lowercase() }.orEmpty()
            for (child in children) {
                val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                if (child.isDirectory) {
                    walk(child, rel)
                } else if (child.isFile) {
                    if (child.name.endsWith(".tmp", ignoreCase = true)) continue
                    if (prefix.isEmpty() && excludeTopLevel.contains(child.name)) continue
                    if (isSafeRelPath(rel)) out.add(rel to child)
                }
            }
        }
        if (root.isDirectory) walk(root, "")
        return out.sortedBy { it.first }
    }

    private fun isAlreadyUpToDate(
        projsById: Map<String, JSONObject>,
        revsMap: JSONObject,
        pid: String,
        stateSha: String,
        sortedAssetHashes: List<String>,
    ): Boolean {
        val existing = projsById[pid] ?: return false
        val existingHead = existing.optString("headRevisionId")
        if (existing.optString("lifecycle") != "ACTIVE" || existingHead.isEmpty() || !revsMap.has(existingHead)) return false
        val revObj = revsMap.getJSONObject(existingHead)
        val prevStateSha = revObj.optJSONObject("stateObject")?.optString("sha256")
        if (prevStateSha != stateSha) return false
        val prevAssets = revObj.optJSONArray("assets") ?: JSONArray()
        val prevHashes = mutableListOf<String>()
        for (j in 0 until prevAssets.length()) prevHashes.add(prevAssets.getJSONObject(j).optString("sha256"))
        prevHashes.sort()
        return prevHashes == sortedAssetHashes
    }

    /**
     * Alias retrocompatível para [ingestAllLocalProjects]: descobre e ingere projetos locais de
     * Estúdio Musical, Pacotes de Figurinhas, Estúdio de Vídeo e Estúdio de Imagem em streaming.
     */
    fun ingestLocalMusicProjects(emitStandaloneProgress: Boolean = false): Int =
        ingestAllLocalProjects(emitStandaloneProgress)

    /**
     * Descobre e ingere automaticamente todos os projetos locais suportados (Estúdio Musical,
     * Pacotes de Figurinhas, Estúdio de Vídeo e Estúdio de Imagem) em streaming (sem carregar
     * arquivos grandes inteiros em RAM), respeitando lixeira e tombstones.
     */
    fun ingestAllLocalProjects(emitStandaloneProgress: Boolean = false): Int {
        if (emitStandaloneProgress) {
            if (isSyncActive() || !syncLock.tryLock()) return 0
            try {
                return ingestAllLocalProjectsLocked(emitStandaloneProgress = true)
            } finally {
                syncLock.unlock()
            }
        }
        return ingestAllLocalProjectsLocked(emitStandaloneProgress = false)
    }

    /** Arquivo de um projeto local a indexar: caminho relativo, arquivo, tipo e papel do blob. */
    private class IngestFile(val relPath: String, val file: File, val mime: String, val role: String, val originalName: String)

    /**
     * Projeto local candidato a indexação. `quickFingerprint` usa só metadados (estado JSON + nome,
     * tamanho e data de cada mídia), então conferir 60 GiB de projetos leva milissegundos; o SHA-256
     * das mídias só é calculado quando essa impressão digital muda (edição real no aparelho).
     */
    private class IngestCandidate(
        val diskKey: String,
        val moduleId: String,
        val projectId: String,
        val title: String,
        val quickFingerprint: String,
        val files: List<IngestFile>,
        val dedupeAssets: Boolean,
        val stateMtime: Long = 0L,
        val buildState: (Map<String, String>) -> JSONObject,
    ) {
        /** Instante da última alteração no aparelho (estado ou mídia): base da regra "a última alteração vale". */
        val editedAtMs: Long get() = maxOf(stateMtime, files.maxOfOrNull { it.file.lastModified() } ?: 0L)
    }

    private fun quickFingerprintOf(moduleId: String, stateKey: String, files: List<IngestFile>): String {
        val sb = StringBuilder()
        sb.append("slt-disk:v1\n").append(moduleId).append('\n').append(CanonicalJson.sha256Hex(stateKey)).append('\n')
        for (f in files) {
            sb.append(f.relPath).append(':').append(f.file.length()).append(':').append(f.file.lastModified()).append('\n')
        }
        return CanonicalJson.sha256Hex(sb.toString())
    }

    private fun filesManifest(files: List<IngestFile>, shas: Map<String, String>): JSONArray {
        val arr = JSONArray()
        for (f in files) {
            arr.put(
                JSONObject()
                    .put("relPath", f.relPath)
                    .put("sha256", shas.getValue(f.relPath))
                    .put("bytes", f.file.length())
                    .put("mime", f.mime),
            )
        }
        return arr
    }

    /** `filesDir/musica/<id>/projeto.json` + só as mídias referenciadas (`midias/<id>.wav`). */
    private fun musicCandidate(dir: File): IngestCandidate? {
        val projFile = File(dir, "projeto.json").takeIf { it.isFile } ?: return null
        val stateObj = JSONObject(projFile.readText(Charsets.UTF_8))
        val pid = stateObj.optString("id").ifBlank { dir.name }
        val title = stateObj.optString("titulo").ifBlank { stateObj.optString("title").ifBlank { dir.name } }
        val midiasDir = File(dir, "midias")
        val referenced = linkedSetOf<String>()
        stateObj.optJSONArray("midias")?.let { arr ->
            for (i in 0 until arr.length()) {
                val id = arr.optJSONObject(i)?.optString("id").orEmpty()
                if (id.isNotEmpty() && isSafeRelPath(id) && !id.contains("/")) referenced.add("$id.wav")
            }
        }
        val wavFiles = if (referenced.isNotEmpty()) {
            referenced.map { File(midiasDir, it) }.filter { it.isFile }
        } else {
            midiasDir.listFiles { f -> f.isFile && f.name.endsWith(".wav", ignoreCase = true) }?.toList().orEmpty()
        }.sortedBy { it.name.lowercase() }
        val files = wavFiles.map { IngestFile(it.name, it, "audio/wav", "audio", it.name) }
        val stateKey = CanonicalJson.serialize(stateObj)
        return IngestCandidate(pid, "music-studio", pid, title, quickFingerprintOf("music-studio", stateKey, files), files, false, stateMtime = projFile.lastModified()) { stateObj }
    }

    /** `filesDir/figurinhas/<packId>/pacote.json` + webp, bandeja, projetos e sons. */
    private fun stickerCandidate(dir: File): IngestCandidate? {
        val packId = dir.name
        if (!Pacotes.idValido(packId)) return null
        val pacoteFile = File(dir, "pacote.json").takeIf { it.isFile } ?: return null
        val pacoteText = pacoteFile.readText(Charsets.UTF_8)
        val pacoteJson = JSONObject(pacoteText)
        val title = pacoteJson.optString("nome").ifBlank { packId }
        val files = collectFilesRecursively(dir, excludeTopLevel = setOf("pacote.json")).map { (rel, f) ->
            IngestFile(rel, f, guessMime(rel), "sticker-file", File(rel).name)
        }
        val pid = "sticker-$packId"
        return IngestCandidate(pid, "stickers", pid, title, quickFingerprintOf("stickers", pacoteText, files), files, true, stateMtime = pacoteFile.lastModified()) { shas ->
            JSONObject()
                .put("format", "slt.sticker-pack.v1")
                .put("packId", packId)
                .put("pacote", pacoteJson)
                .put("files", filesManifest(files, shas))
        }
    }

    /** Área de trabalho atual do Estúdio de Vídeo (`filesDir/estudio/atual`), com `cloud_id` persistente. */
    private fun videoAtualCandidate(): IngestCandidate? {
        val videoAtualDir = File(filesRoot, "estudio/atual")
        val atualProjFile = File(videoAtualDir, "projeto.json").takeIf { it.isFile } ?: return null
        val projText = atualProjFile.readText(Charsets.UTF_8)
        val upgraded = Criacao.atualizar(Projeto.deJson(JSONObject(projText)))
        val hasContent = upgraded.clipes.isNotEmpty() || upgraded.camadas.isNotEmpty() ||
            upgraded.textos.isNotEmpty() || upgraded.audios.isNotEmpty()
        if (!hasContent) return null
        val cloudIdFile = File(videoAtualDir, "cloud_id")
        val pid = cloudIdFile.takeIf { it.isFile }?.readText(Charsets.UTF_8)?.trim()
            ?.takeIf { it.isNotBlank() && isSafeRelPath(it) && !it.contains("/") }
            ?: "video-${UUID.randomUUID()}".also {
                videoAtualDir.mkdirs()
                atomicWrite(cloudIdFile, it.toByteArray(Charsets.UTF_8))
            }
        val metaTitle = File(videoAtualDir, "meta.json").takeIf { it.isFile }?.let {
            runCatching { JSONObject(it.readText(Charsets.UTF_8)).optString("title") }.getOrNull()
        }
        val title = metaTitle?.takeIf { it.isNotBlank() } ?: "Estúdio de Vídeo · ${upgraded.destino} (${upgraded.saida})"
        val pathMap = linkedMapOf<String, String>()
        val files = mutableListOf<IngestFile>()
        for ((idx, path) in Criacao.arquivos(upgraded).withIndex()) {
            val mf = File(path)
            if (!mf.isFile) return null // mídia ausente: não grava revisão quebrada
            val ext = mf.extension.lowercase().replace(Regex("[^a-z0-9]"), "").take(10).ifBlank { "bin" }
            val relPath = "midias/${idx.toString().padStart(3, '0')}.$ext"
            pathMap[path] = relPath
            files.add(IngestFile(relPath, mf, guessMime(relPath), "video-media", File(relPath).name))
        }
        val qfp = quickFingerprintOf("video-studio", "$projText\n$title", files)
        return IngestCandidate("video-atual:$pid", "video-studio", pid, title, qfp, files, true, stateMtime = atualProjFile.lastModified()) { shas ->
            val portableProj = Criacao.mapear(upgraded) { pathMap.getValue(it) }
            JSONObject()
                .put("format", "slt.video-studio.v1")
                .put("title", title)
                .put("projeto", portableProj.paraJson())
                .put("files", filesManifest(files, shas))
        }
    }

    /** Biblioteca do Estúdio de Vídeo (`filesDir/estudio/projetos/<id>`). */
    private fun videoLibCandidate(dir: File): IngestCandidate? {
        val pid = dir.name
        val projFile = File(dir, "projeto.json").takeIf { it.isFile } ?: return null
        val projText = projFile.readText(Charsets.UTF_8)
        val parsed = Criacao.atualizar(Projeto.deJson(JSONObject(projText)))
        val metaTitle = File(dir, "meta.json").takeIf { it.isFile }?.let {
            runCatching { JSONObject(it.readText(Charsets.UTF_8)).optString("title") }.getOrNull()
        }
        val title = metaTitle?.takeIf { it.isNotBlank() } ?: "Estúdio de Vídeo · ${parsed.destino} (${parsed.saida})"
        val files = mutableListOf<IngestFile>()
        for (relPath in Criacao.arquivos(parsed).sorted()) {
            if (!isSafeRelPath(relPath)) return null
            val mf = File(dir, relPath)
            if (!mf.isFile) return null
            files.add(IngestFile(relPath, mf, guessMime(relPath), "video-media", File(relPath).name))
        }
        val qfp = quickFingerprintOf("video-studio", "$projText\n$title", files)
        return IngestCandidate(pid, "video-studio", pid, title, qfp, files, true, stateMtime = projFile.lastModified()) { shas ->
            JSONObject()
                .put("format", "slt.video-studio.v1")
                .put("title", title)
                .put("projeto", parsed.paraJson())
                .put("files", filesManifest(files, shas))
        }
    }

    /** Estúdio de Imagem (`filesDir/imagem/<documentId>/manifest.json` + `assets/<sha256>`). */
    private fun imageCandidate(dir: File): IngestCandidate? {
        val manifestFile = File(dir, "manifest.json").takeIf { it.isFile } ?: return null
        val manifestText = manifestFile.readText(Charsets.UTF_8)
        val manifestJson = JSONObject(manifestText)
        val docId = manifestJson.optString("documentId").ifBlank { dir.name }
        val title = manifestJson.optString("title").ifBlank { "Projeto de imagem" }
        val referenced = linkedSetOf<String>()
        val layers = manifestJson.optJSONArray("layers") ?: JSONArray()
        for (i in 0 until layers.length()) {
            val assetId = layers.getJSONObject(i).optString("asset")
            if (assetId.matches(Regex("^[a-f0-9]{64}$"))) referenced.add(assetId)
        }
        val files = mutableListOf<IngestFile>()
        for (assetId in referenced.sorted()) {
            val af = File(File(dir, "assets"), assetId)
            if (!af.isFile) return null
            files.add(IngestFile("assets/$assetId", af, "application/octet-stream", "image-asset", assetId))
        }
        val qfp = quickFingerprintOf("image-editor", manifestText, files)
        return IngestCandidate(docId, "image-editor", docId, title, qfp, files, false, stateMtime = manifestFile.lastModified()) { shas ->
            JSONObject()
                .put("format", "slt.image-editor.v1")
                .put("documentId", docId)
                .put("manifest", manifestJson)
                .put("files", filesManifest(files, shas))
        }
    }

    /** Pasta em disco onde a materialização grava cada módulo (mesma regra de [isProjectMaterializedLocally]). */
    private fun materializedDirFor(projectId: String, moduleId: String): File? = when (moduleId) {
        "music-studio" -> File(File(filesRoot, "musica"), projectId)
        "stickers" -> projectId.removePrefix("sticker-").takeIf { Pacotes.idValido(it) }?.let { File(File(filesRoot, "figurinhas"), it) }
        "video-studio" -> File(File(filesRoot, "estudio/projetos"), projectId)
        "image-editor" -> File(File(filesRoot, "imagem"), projectId)
        else -> null
    }?.takeIf { isSafeRelPath(projectId) && !projectId.contains("/") }

    private fun candidateFor(projectId: String, moduleId: String): IngestCandidate? {
        val dir = materializedDirFor(projectId, moduleId)?.takeIf { it.isDirectory } ?: return null
        return runCatching {
            when (moduleId) {
                "music-studio" -> musicCandidate(dir)
                "stickers" -> stickerCandidate(dir)
                "video-studio" -> videoLibCandidate(dir)
                "image-editor" -> imageCandidate(dir)
                else -> null
            }
        }.getOrNull()
    }

    // ---- Estado do disco: qual revisão cada pasta local espelha e com qual impressão digital ----

    private fun loadDiskState(): JSONObject =
        runCatching { if (diskStateFile.isFile) JSONObject(diskStateFile.readText(Charsets.UTF_8)) else JSONObject() }
            .getOrDefault(JSONObject())

    private fun saveDiskState(obj: JSONObject) {
        atomicWrite(diskStateFile, CanonicalJson.serialize(obj).toByteArray(Charsets.UTF_8))
    }

    private fun recordDisk(diskKey: String, quickFingerprint: String, revisionId: String?) {
        val ds = loadDiskState()
        ds.put(diskKey, JSONObject().put("qfp", quickFingerprint).put("rev", revisionId.orEmpty()))
        saveDiskState(ds)
    }

    private fun diskRevisionOf(diskKey: String): String? =
        loadDiskState().optJSONObject(diskKey)?.optString("rev")

    private fun forgetDisk(diskKey: String) {
        val ds = loadDiskState()
        if (ds.has(diskKey)) {
            ds.remove(diskKey)
            saveDiskState(ds)
        }
    }

    /** Depois de gravar uma revisão vinda da nuvem no disco, registra que a pasta espelha [revisionId]. */
    private fun recordMaterialized(projectId: String, moduleId: String, revisionId: String) {
        val cand = candidateFor(projectId, moduleId) ?: return
        recordDisk(cand.diskKey, cand.quickFingerprint, revisionId)
    }

    private fun ingestAllLocalProjectsLocked(emitStandaloneProgress: Boolean): Int {
        val cat = loadCatalog()
        val trashedIds = mutableSetOf<String>()
        val trashArr = cat.optJSONArray("trash") ?: JSONArray()
        for (i in 0 until trashArr.length()) trashedIds.add(trashArr.getJSONObject(i).optString("projectId"))
        val purgedIds = mutableSetOf<String>()
        val tombArr = cat.optJSONArray("tombstones") ?: JSONArray()
        for (i in 0 until tombArr.length()) purgedIds.add(tombArr.getJSONObject(i).optString("entityId"))

        val projsById = mutableMapOf<String, JSONObject>()
        val projsArr = cat.optJSONArray("projects") ?: JSONArray()
        for (i in 0 until projsArr.length()) {
            val p = projsArr.getJSONObject(i)
            projsById[p.getString("projectId")] = p
            if (p.optString("lifecycle") == "TRASHED") trashedIds.add(p.getString("projectId"))
            if (p.optString("lifecycle") == "PURGED") purgedIds.add(p.getString("projectId"))
        }
        val revsMap = cat.optJSONObject("revisions") ?: JSONObject()
        val deletedAtById = deletionTimes(cat)

        // Fase A: descobre os projetos e compara só metadados com o último estado conhecido do disco.
        // Projeto excluído (Lixeira ou de vez) só volta se foi editado DEPOIS da exclusão: a última alteração vale.
        val candidates = mutableListOf<IngestCandidate>()
        val resurrected = mutableSetOf<String>()
        fun collect(block: () -> IngestCandidate?) {
            runCatching { block() }.getOrNull()?.let { c ->
                val deleted = c.projectId in trashedIds || c.projectId in purgedIds
                if (!deleted) {
                    candidates.add(c)
                } else if (!c.diskKey.startsWith("video-atual:") &&
                    CloudSyncDuplicates.decideLastWriterWins(c.editedAtMs, (deletedAtById[c.projectId] ?: 0L) + 1L) == "incoming"
                ) {
                    resurrected.add(c.projectId)
                    candidates.add(c)
                }
            }
        }
        File(filesRoot, "musica").listFiles { f -> f.isDirectory }?.sortedBy { it.name }?.forEach { d -> collect { musicCandidate(d) } }
        File(filesRoot, "figurinhas").listFiles { f -> f.isDirectory }?.sortedBy { it.name }?.forEach { d -> collect { stickerCandidate(d) } }
        collect { videoAtualCandidate() }
        val atualIds = candidates.filter { it.diskKey.startsWith("video-atual:") }.map { it.projectId }.toSet()
        File(filesRoot, "estudio/projetos").listFiles { f -> f.isDirectory }?.sortedBy { it.name }?.forEach { d ->
            if (d.name !in atualIds) collect { videoLibCandidate(d) }
        }
        File(filesRoot, "imagem").listFiles { f -> f.isDirectory }?.sortedBy { it.name }?.forEach { d -> collect { imageCandidate(d) } }

        val diskState = loadDiskState()
        var diskChanged = false
        var catChanged = false

        if (resurrected.isNotEmpty()) {
            // Editado neste aparelho depois de excluído: volta a ser um projeto ativo e é enviado de novo.
            for (pid in resurrected) {
                removeLocalTrashEntry(cat, pid)
                removeLocalTombstone(cat, pid)
                projsById[pid]?.let { p ->
                    if (p.optString("lifecycle") == "PURGED") p.remove("headRevisionId")
                    p.put("lifecycle", "ACTIVE")
                    p.put("syncState", "queued")
                }
                trashedIds.remove(pid)
                purgedIds.remove(pid)
                diskState.remove(pid)
            }
            catChanged = true
            diskChanged = true
        }

        // Projeto apagado do aparelho por fora da Central (no próprio estúdio): a cópia da nuvem fica intacta e
        // não volta a ser baixada sozinha. A Central mostra "Só na nuvem" com "Baixar aqui" ou "Excluir do SLT Cloud".
        val presentKeys = candidates.map { it.diskKey }.toSet()
        val goneKeys = mutableListOf<String>()
        for (key in diskState.keys()) {
            if (key in presentKeys || key.startsWith("video-atual:")) continue
            val p = projsById[key]
            if (p == null || p.optString("lifecycle", "ACTIVE") != "ACTIVE") { goneKeys.add(key); continue }
            if (p.optBoolean("deviceRemoved", false)) { goneKeys.add(key); continue }
            val mod = p.optString("moduleId")
            if (isProjectMaterializedLocally(key, mod)) continue
            // Só "synced" garante que a nuvem tem exatamente o que estava aqui ("queued" pode nunca ter subido).
            if (p.optString("headRevisionId").isNotEmpty() && p.optString("syncState") == "synced") {
                p.put("deviceRemoved", true)
                p.put("syncState", "remoteOnly")
            } else {
                // Sem cópia confirmada na nuvem: vai para a Lixeira deste aparelho em vez de ser enviado depois.
                val nowMs = System.currentTimeMillis()
                p.put("lifecycle", "TRASHED")
                p.put("syncState", "trashed")
                addLocalTrashEntry(
                    cat, key, mod, p.optString("title"), p.optString("headRevisionId"),
                    nowMs, CloudSyncConstants.computeTrashPurgeAfter(nowMs), p.optLong("estimatedBytes", 0L),
                )
            }
            catChanged = true
            goneKeys.add(key)
        }
        for (k in goneKeys) diskState.remove(k)
        if (goneKeys.isNotEmpty()) diskChanged = true

        val toHash = mutableListOf<IngestCandidate>()
        for (c in candidates) {
            val existingRemoved = projsById[c.projectId]?.takeIf { it.optBoolean("deviceRemoved", false) }
            if (existingRemoved != null) {
                // O espaço de trabalho do vídeo não "traz de volta" um projeto tirado do aparelho.
                if (c.diskKey.startsWith("video-atual:")) continue
                // A pasta voltou (cópia manual ou "Baixar aqui"): o projeto volta a ficar neste aparelho.
                existingRemoved.remove("deviceRemoved")
                existingRemoved.put("syncState", "synced")
                catChanged = true
            }
            val rec = diskState.optJSONObject(c.diskKey)
            val catalogued = projsById[c.projectId]?.optString("lifecycle", "ACTIVE") == "ACTIVE"
            // Impressão digital igual, mas sem projeto ativo no catálogo: precisa ser indexado de novo.
            if (rec != null && rec.optString("qfp") == c.quickFingerprint && catalogued) continue
            val existing = projsById[c.projectId]
            if (rec == null && existing != null && existing.optString("lifecycle", "ACTIVE") == "ACTIVE" && c.projectId !in resurrected) {
                // Primeira execução desta versão para um projeto já catalogado: adota o disco atual como
                // referência sem gerar revisão nova (evita reenviar e ramificar cópias que só diferiam em
                // arquivos soltos ou na serialização).
                diskState.put(c.diskKey, JSONObject().put("qfp", c.quickFingerprint).put("rev", existing.optString("headRevisionId")))
                diskChanged = true
                continue
            }
            toHash.add(c)
        }
        if (diskChanged) saveDiskState(diskState)
        if (catChanged) saveCatalog(cat)
        if (toHash.isEmpty()) return 0

        // Fase B: SHA-256 em streaming só dos projetos alterados, com progresso real.
        val totalScanBytes = toHash.sumOf { c -> c.files.sumOf { it.file.length() } }
        val scanSpeed = AndroidSpeedTracker()
        var scannedBytes = 0L
        var ingested = 0
        try {
            for (c in toHash) {
                checkCancelled()
                runCatching {
                    val shas = linkedMapOf<String, String>()
                    for (f in c.files) {
                        checkCancelled()
                        if (emitStandaloneProgress && totalScanBytes > 0L) {
                            reportProgress(
                                phase = "Indexando alterações locais",
                                detail = "\"${c.title}\" · ${f.relPath}",
                                percent = scannedBytes * 100f / totalScanBytes,
                                bytesTransferred = scannedBytes,
                                totalBytes = totalScanBytes,
                                speed = scanSpeed,
                            )
                        }
                        shas[f.relPath] = cachedSha256(f.file)
                        scannedBytes += f.file.length()
                    }
                    val stateObj = c.buildState(shas)
                    val stateSha = CanonicalJson.sha256Hex(CanonicalJson.serialize(stateObj).toByteArray(Charsets.UTF_8))
                    val assetFiles = mutableListOf<AssetFileSpec>()
                    val seen = mutableSetOf<String>()
                    for (f in c.files) {
                        val sha = shas.getValue(f.relPath)
                        if (c.dedupeAssets && !seen.add(sha)) continue
                        assetFiles.add(AssetFileSpec(f.file, sha, f.originalName, f.mime, f.role))
                    }
                    val assetHashes = assetFiles.map { it.sha256 }.sorted()
                    if (isAlreadyUpToDate(projsById, revsMap, c.projectId, stateSha, assetHashes)) {
                        recordDisk(c.diskKey, c.quickFingerprint, projsById[c.projectId]?.optString("headRevisionId"))
                        return@runCatching
                    }
                    saveProjectLocalFromFiles(
                        moduleId = c.moduleId,
                        title = c.title,
                        state = stateObj,
                        assetFiles = assetFiles,
                        projectId = c.projectId,
                        editedAtMs = c.editedAtMs,
                    )
                    val newHead = loadCatalog().optJSONArray("projects")?.let { arr ->
                        (0 until arr.length()).map { arr.getJSONObject(it) }.firstOrNull { it.optString("projectId") == c.projectId }
                    }?.optString("headRevisionId")
                    recordDisk(c.diskKey, c.quickFingerprint, newHead)
                    ingested++
                }.onFailure { if (it is CancellationException) throw it }
            }
        } finally {
            flushFileHashes()
            if (emitStandaloneProgress) {
                reportProgress("Concluído", "", 100f, 0L, 0L, isActive = false)
            }
        }
        return ingested
    }

    private fun saveProjectLocalFromFiles(
        moduleId: String,
        title: String,
        state: JSONObject,
        assetFiles: List<AssetFileSpec>,
        projectId: String,
        editedAtMs: Long = System.currentTimeMillis(),
    ): String {
        val caps = CloudSyncConstants.REGISTERED_MODULES[moduleId] ?: error("Módulo não registrado: $moduleId")
        val existingHead = listProjects().firstOrNull { it.projectId == projectId }?.headRevisionId
        val stateBytes = CanonicalJson.serialize(state).toByteArray(Charsets.UTF_8)
        val (stateSha, stateLen) = putBlob(stateBytes)
        val assetsArr = JSONArray()
        var totalBytes = stateLen.toLong()
        for (spec in assetFiles) {
            val (sha, len) = putBlobFromFile(spec.file, spec.sha256)
            totalBytes += len
            val obj = JSONObject()
                .put("assetId", UUID.randomUUID().toString())
                .put("sha256", sha)
                .put("bytes", len)
                .put("mime", spec.mime)
                .put("role", spec.role)
                .put("required", true)
            if (spec.originalName.isNotBlank()) obj.put("originalName", File(spec.originalName).name)
            assetsArr.put(obj)
        }
        val revId = UUID.randomUUID().toString()
        val nowIso = Instant.now().toString()
        val parents = JSONArray().apply { if (!existingHead.isNullOrEmpty()) put(existingHead) }
        val manifest = JSONObject()
            .put("format", "slt.project")
            .put("schemaVersion", 1)
            .put("projectId", projectId)
            .put("moduleId", moduleId)
            .put("moduleSchemaVersion", 1)
            .put("title", title.take(256))
            .put("createdAt", nowIso)
            .put("revisionId", revId)
            .put("parents", parents)
            .put("authorDeviceId", currentSession?.deviceId ?: UUID.randomUUID().toString())
            .put("stateObject", JSONObject().put("sha256", stateSha).put("bytes", stateLen))
            .put("assets", assetsArr)
            .put("requiredCapabilities", JSONArray(listOf(caps.first())))
            .put("optionalCapabilities", JSONArray(caps.drop(1)))
            .put("extensions", JSONObject().put("editedAtMs", editedAtMs))

        val cat = loadCatalog()
        cat.getJSONObject("revisions").put(revId, manifest)
        val projs = cat.getJSONArray("projects")
        val updatedProjs = JSONArray()
        for (i in 0 until projs.length()) {
            val p = projs.getJSONObject(i)
            if (p.getString("projectId") != projectId) updatedProjs.put(p)
        }
        updatedProjs.put(
            JSONObject()
                .put("projectId", projectId)
                .put("moduleId", moduleId)
                .put("title", title.take(256))
                .put("lifecycle", "ACTIVE")
                .put("syncState", if (currentSession != null) "queued" else "localOnly")
                .put("headRevisionId", revId)
                .put("updatedAt", nowIso)
                .put("estimatedBytes", totalBytes),
        )
        cat.put("projects", updatedProjs)
        saveCatalog(cat)
        return projectId
    }

    private fun isProjectMaterializedLocally(pid: String, mod: String): Boolean = when (mod) {
        "music-studio" -> File(File(File(filesRoot, "musica"), pid), "projeto.json").isFile
        "stickers" -> {
            val packId = pid.removePrefix("sticker-")
            Pacotes.idValido(packId) && File(File(File(filesRoot, "figurinhas"), packId), "pacote.json").isFile
        }
        "video-studio" -> File(File(File(filesRoot, "estudio/projetos"), pid), "projeto.json").isFile
        "image-editor" -> File(File(File(filesRoot, "imagem"), pid), "manifest.json").isFile
        else -> true
    }

    private fun materializeMusicProjectLocalFromFiles(projectId: String, stateBytes: ByteArray, assets: List<Pair<String, File>>) {
        val dir = File(File(filesRoot, "musica"), projectId).apply { mkdirs() }
        val midiasDir = File(dir, "midias").apply { mkdirs() }
        for ((origName, blobFile) in assets) {
            val safe = File(origName).name
            if (safe.isBlank() || !blobFile.exists()) continue
            copyFileAtomic(blobFile, File(midiasDir, safe))
        }
        atomicWrite(File(dir, "projeto.json"), stateBytes)
    }

    private fun materializeStickerPackLocalFromFiles(stateBytes: ByteArray, blobFilesBySha: Map<String, File>) {
        val stateObj = JSONObject(String(stateBytes, Charsets.UTF_8))
        val packId = stateObj.optString("packId")
        val pacoteObj = stateObj.optJSONObject("pacote") ?: return
        if (!Pacotes.idValido(packId)) return
        val dir = File(File(filesRoot, "figurinhas"), packId).apply { mkdirs() }
        val filesArr = stateObj.optJSONArray("files") ?: JSONArray()
        for (i in 0 until filesArr.length()) {
            val entry = filesArr.getJSONObject(i)
            val relPath = entry.optString("relPath")
            val sha = entry.optString("sha256")
            if (!isSafeRelPath(relPath) || sha.isBlank()) continue
            val blobFile = blobFilesBySha[sha] ?: getBlobFile(sha) ?: continue
            val target = File(dir, relPath)
            target.parentFile?.mkdirs()
            copyFileAtomic(blobFile, target)
        }
        atomicWrite(File(dir, "pacote.json"), pacoteObj.toString().toByteArray(Charsets.UTF_8))
    }

    private fun materializeVideoProjectLocalFromFiles(projectId: String, stateBytes: ByteArray, blobFilesBySha: Map<String, File>) {
        if (!isSafeRelPath(projectId) || projectId.contains("/")) return
        val stateObj = JSONObject(String(stateBytes, Charsets.UTF_8))
        val projObj = stateObj.optJSONObject("projeto") ?: return
        val title = stateObj.optString("title").ifBlank { "Estúdio de Vídeo" }
        val dir = File(File(filesRoot, "estudio/projetos"), projectId).apply { mkdirs() }
        val filesArr = stateObj.optJSONArray("files") ?: JSONArray()
        for (i in 0 until filesArr.length()) {
            val entry = filesArr.getJSONObject(i)
            val relPath = entry.optString("relPath")
            val sha = entry.optString("sha256")
            if (!isSafeRelPath(relPath) || sha.isBlank()) continue
            val blobFile = blobFilesBySha[sha] ?: getBlobFile(sha) ?: continue
            val target = File(dir, relPath)
            target.parentFile?.mkdirs()
            copyFileAtomic(blobFile, target)
        }
        atomicWrite(File(dir, "meta.json"), JSONObject().put("title", title).put("projectId", projectId).toString().toByteArray(Charsets.UTF_8))
        atomicWrite(File(dir, "projeto.json"), projObj.toString().toByteArray(Charsets.UTF_8))
    }

    private fun materializeImageProjectLocalFromFiles(projectId: String, stateBytes: ByteArray, blobFilesBySha: Map<String, File>) {
        val stateObj = JSONObject(String(stateBytes, Charsets.UTF_8))
        val manifestObj = stateObj.optJSONObject("manifest") ?: return
        val docId = stateObj.optString("documentId").ifBlank { manifestObj.optString("documentId").ifBlank { projectId } }
        if (!isSafeRelPath(docId) || docId.contains("/")) return
        val dir = File(File(filesRoot, "imagem"), docId).apply { mkdirs() }
        val filesArr = stateObj.optJSONArray("files") ?: JSONArray()
        for (i in 0 until filesArr.length()) {
            val entry = filesArr.getJSONObject(i)
            val relPath = entry.optString("relPath")
            val sha = entry.optString("sha256")
            if (!isSafeRelPath(relPath) || sha.isBlank()) continue
            val blobFile = blobFilesBySha[sha] ?: getBlobFile(sha) ?: continue
            val target = File(dir, relPath)
            target.parentFile?.mkdirs()
            copyFileAtomic(blobFile, target)
        }
        atomicWrite(File(dir, "manifest.json"), manifestObj.toString().toByteArray(Charsets.UTF_8))
    }

    internal fun materializeProjectLocal(
        projectId: String,
        moduleId: String,
        stateBytes: ByteArray,
        materializedAssets: List<Pair<String, File>>,
        blobFilesBySha: Map<String, File>,
    ) {
        when (moduleId) {
            "music-studio" -> materializeMusicProjectLocalFromFiles(projectId, stateBytes, materializedAssets)
            "stickers" -> materializeStickerPackLocalFromFiles(stateBytes, blobFilesBySha)
            "video-studio" -> materializeVideoProjectLocalFromFiles(projectId, stateBytes, blobFilesBySha)
            "image-editor" -> materializeImageProjectLocalFromFiles(projectId, stateBytes, blobFilesBySha)
        }
    }

    fun syncNow(): AndroidSyncResult {
        if (!syncLock.tryLock()) {
            throw IllegalStateException("Já existe uma sincronização ou backup em andamento.")
        }
        cancelFlag.set(false)
        _isRunning.value = true
        try {
            reportProgress("Preparando sincronização", "Verificando projetos locais (Música, Vídeo, Imagem e Figurinhas)…", 0f, 0L, 0L)
            val sess = refreshSessionFromServer()
            if (sess.deletionPending) {
                error("A sincronização está pausada porque sua conta do SLT Cloud Sync está em exclusão pendente.")
            }
            checkCancelled()
            ingestAllLocalProjectsLocked(emitStandaloneProgress = false)
            checkCancelled()

            val ns = sess.driveNamespace
            val gen = sess.generation
            var pushed = pushLifecycleOps(sess, gen)

            // 1. PUSH: reserva todos os blobs pendentes primeiro para obter o total EXATO de bytes a enviar
            val cat = loadCatalog()
            val projs = cat.getJSONArray("projects")
            val revsMap = cat.getJSONObject("revisions")

            data class PushPlanItem(
                val projJson: JSONObject,
                val pid: String,
                val mod: String,
                val title: String,
                val headRevId: String,
                val manifestObj: JSONObject,
                val stateObjRef: JSONObject,
                val assetsArr: JSONArray,
                val mimeBySha: Map<String, String>,
                val opId: String,
                val reservations: JSONArray,
            )

            val pushPlan = mutableListOf<PushPlanItem>()
            val seenUploadShas = mutableSetOf<String>()
            var totalUploadBytes = 0L
            var totalUploadFiles = 0

            for (i in 0 until projs.length()) {
                checkCancelled()
                val p = projs.getJSONObject(i)
                val lifecycle = p.optString("lifecycle", "ACTIVE")
                val st = p.optString("syncState", "localOnly")
                if (lifecycle != "ACTIVE" || st !in setOf("queued", "localOnly", "failedRetryable", "conflict")) continue
                val pid = p.getString("projectId")
                val mod = p.getString("moduleId")
                val title = p.optString("title", pid)
                val headRevId = p.optString("headRevisionId")
                if (headRevId.isEmpty() || !revsMap.has(headRevId)) continue
                val manifestObj = revsMap.getJSONObject(headRevId)
                val stateObjRef = manifestObj.getJSONObject("stateObject")
                val stateSha = stateObjRef.getString("sha256")
                val stateLen = stateObjRef.getLong("bytes")
                val assetsArr = manifestObj.optJSONArray("assets") ?: JSONArray()

                val blobReqs = JSONArray().put(JSONObject().put("sha256", stateSha).put("bytes", stateLen))
                val mimeBySha = mutableMapOf(stateSha to "application/json")
                for (a in 0 until assetsArr.length()) {
                    val ao = assetsArr.getJSONObject(a)
                    val aSha = ao.getString("sha256")
                    if (!mimeBySha.containsKey(aSha)) {
                        mimeBySha[aSha] = ao.optString("mime", "application/octet-stream")
                        blobReqs.put(JSONObject().put("sha256", aSha).put("bytes", ao.getLong("bytes")))
                    }
                }

                val opId = UUID.randomUUID().toString()
                val reserveConn = (URL("$apiBase/api/cloud-sync/v1/blobs/reserve").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("Authorization", "Bearer ${sess.sessionToken}")
                    setRequestProperty("Content-Type", "application/json")
                    connectTimeout = 20_000
                    readTimeout = 30_000
                }
                reserveConn.outputStream.use {
                    it.write(JSONObject().put("opId", opId).put("generation", gen).put("blobs", blobReqs).toString().toByteArray(Charsets.UTF_8))
                }
                if (reserveConn.responseCode !in 200..299) error("Falha ao reservar blobs (HTTP ${reserveConn.responseCode}).")
                val reserveJson = JSONObject(reserveConn.inputStream.bufferedReader().readText())
                val reservations = reserveJson.getJSONArray("reservations")
                for (rIdx in 0 until reservations.length()) {
                    val rObj = reservations.getJSONObject(rIdx)
                    if (!rObj.optBoolean("alreadyUploaded", false)) {
                        val sha = rObj.getString("sha256")
                        if (seenUploadShas.add(sha)) {
                            val fileLen = getBlobFile(sha)?.length() ?: rObj.optLong("bytes", 0L)
                            totalUploadBytes += fileLen
                            totalUploadFiles++
                        }
                    }
                }
                pushPlan.add(PushPlanItem(p, pid, mod, title, headRevId, manifestObj, stateObjRef, assetsArr, mimeBySha, opId, reservations))
            }

            val uploadSpeed = AndroidSpeedTracker()
            val uploadedShasThisRun = mutableSetOf<String>()
            var uploadedTotal = 0L
            var uploadedFileIndex = 0

            for ((idxPos, item) in pushPlan.withIndex()) {
                checkCancelled()
                for (rIdx in 0 until item.reservations.length()) {
                    checkCancelled()
                    val rObj = item.reservations.getJSONObject(rIdx)
                    val sha = rObj.getString("sha256")
                    if (rObj.optBoolean("alreadyUploaded", false) || uploadedShasThisRun.contains(sha)) continue
                    uploadedFileIndex++
                    val driveFileId = rObj.optString("driveFileId")
                    val driveName = rObj.getString("driveName")
                    val blobFile = getBlobFile(sha) ?: error("Blob local ausente: $sha")
                    val appProps = JSONObject()
                        .put("sltNamespace", ns)
                        .put("kind", "blob")
                        .put("schema", "1")
                        .put("opaqueId", sha)
                        .put("gen", gen.toString())
                        .put("hash", sha)
                    val uploadedId = uploadDriveFile(
                        preallocatedFileId = driveFileId.ifBlank { null },
                        name = driveName,
                        mimeType = item.mimeBySha[sha] ?: "application/octet-stream",
                        file = blobFile,
                        appProperties = appProps,
                        onBytesSent = { delta ->
                            uploadedTotal += delta
                            val denom = maxOf(totalUploadBytes, uploadedTotal)
                            val pct = if (denom > 0L) uploadedTotal * 100f / denom else 100f
                            reportProgress(
                                phase = "Enviando ao Google Drive (${idxPos + 1}/${pushPlan.size})",
                                detail = "\"${item.title}\" · arquivo $uploadedFileIndex/${totalUploadFiles.coerceAtLeast(1)}",
                                percent = pct,
                                bytesTransferred = uploadedTotal,
                                totalBytes = denom,
                                speed = uploadSpeed,
                            )
                        },
                    )
                    val confirmConn = (URL("$apiBase/api/cloud-sync/v1/blobs/confirm").openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        doOutput = true
                        setRequestProperty("Authorization", "Bearer ${sess.sessionToken}")
                        setRequestProperty("Content-Type", "application/json")
                        connectTimeout = 20_000
                        readTimeout = 30_000
                    }
                    confirmConn.outputStream.use {
                        it.write(JSONObject().put("sha256", sha).put("driveFileId", uploadedId).toString().toByteArray(Charsets.UTF_8))
                    }
                    if (confirmConn.responseCode !in 200..299) error("Falha ao confirmar blob (HTTP ${confirmConn.responseCode}).")
                    uploadedShasThisRun.add(sha)
                }

                // Projetos distintos podem ter o mesmo título (ids diferentes): nunca renomeia projeto novo.
                val activeManifest = item.manifestObj
                val activeTitle = item.title
                val activeStateRef = item.stateObjRef
                val parentsArr = activeManifest.optJSONArray("parents") ?: JSONArray()
                val baseRevId = if (parentsArr.length() > 0) parentsArr.optString(0).ifBlank { null } else null

                // Publica manifesto canônico da revisão no Google Drive
                val revBytes = CanonicalJson.serialize(activeManifest).toByteArray(Charsets.UTF_8)
                val revProps = JSONObject()
                    .put("sltNamespace", ns)
                    .put("kind", "rev")
                    .put("schema", "1")
                    .put("opaqueId", item.headRevId)
                    .put("gen", gen.toString())
                val manifestDriveFileId = uploadDriveObject(
                    preallocatedFileId = null,
                    name = "SLTC1.rev.${item.headRevId}",
                    mimeType = "application/json",
                    contentBytes = revBytes,
                    appProperties = revProps,
                )

                val commitBody = JSONObject()
                    .put("kind", "project")
                    .put("opId", item.opId)
                    .put("generation", gen)
                    .put("projectId", item.pid)
                    .put("moduleId", item.mod)
                    .put("revisionId", item.headRevId)
                    .put("parents", parentsArr)
                    .put("baseRevisionId", baseRevId ?: JSONObject.NULL)
                    .put("stateObject", activeStateRef)
                    .put("assets", item.assetsArr)
                    .put("manifestDriveFileId", manifestDriveFileId)
                    .put("lastWriterWins", true)
                    .put("editedAtMs", editedAtOf(activeManifest, System.currentTimeMillis()))

                val (comCode, comJson) = postJson(sess, "/api/cloud-sync/v1/commits", commitBody, idempotencyKey = item.opId)
                if (comCode == 409 && comJson?.optString("error") == "ENTITY_PURGED") {
                    // Excluído de vez em outro aparelho depois desta edição: a exclusão vale aqui também.
                    item.projJson.put("lifecycle", "PURGED")
                    item.projJson.put("syncState", "purged")
                    addLocalTombstone(cat, item.pid, System.currentTimeMillis())
                    saveCatalog(cat)
                    continue
                }
                if (comCode !in 200..299 || comJson == null) error("Commit falhou (HTTP $comCode).")
                val remoteHead = comJson.optString("head").ifBlank { item.headRevId }
                val superseded = comJson.optBoolean("superseded", false) || comJson.optBoolean("forkRequired", false)
                if (superseded && comJson.optString("lifecycle") == "TRASHED") {
                    // A exclusão feita em outro aparelho é mais recente que esta edição: o projeto sai daqui também
                    // (continua 90 dias na Lixeira do SLT Cloud).
                    item.projJson.put("lifecycle", "TRASHED")
                    item.projJson.put("syncState", "trashed")
                    item.projJson.put("headRevisionId", remoteHead)
                    addLocalTrashEntry(
                        cat, item.pid, item.mod, activeTitle, remoteHead, System.currentTimeMillis(), 0L,
                        item.projJson.optLong("estimatedBytes", 0L),
                    )
                    saveCatalog(cat)
                    materializedDirFor(item.pid, item.mod)?.takeIf { it.isDirectory }?.deleteRecursively()
                    forgetDisk(item.pid)
                    continue
                }
                // Um projeto só em todos os aparelhos: se a versão da nuvem é mais nova, ela vale e o Pull
                // grava essa versão aqui (a impressão digital do disco aponta para a revisão antiga).
                item.projJson.put("syncState", "synced")
                item.projJson.put("headRevisionId", remoteHead)
                saveCatalog(cat)
                if (!superseded && remoteHead != item.headRevId) {
                    // Conteúdo idêntico ao head da nuvem (deduplicado): o disco já espelha esse head.
                    val ds = loadDiskState()
                    val rec = ds.optJSONObject(item.pid)
                    if (rec != null && rec.optString("rev") == item.headRevId) {
                        rec.put("rev", remoteHead)
                        saveDiskState(ds)
                    }
                }
                pushed++
            }

            // 2. PULL: busca estado e manifestos de TODOS os projetos a baixar primeiro para somar o total EXATO de bytes
            checkCancelled()
            enviarSettingsPendentes(sess, gen)
            reportProgress("Verificando atualizações", "Consultando estado da conta no SLT Cloud…", 0f, 0L, 0L)
            val stateJson = fetchRemoteState(sess)
            aplicarSettingsRemotos(stateJson.optJSONArray("settings"))
            val remoteCursor = stateJson.optJSONObject("meta")?.optLong("sequence", 0L) ?: stateJson.optLong("cursor", 0L)
            val devicePlatforms = mutableMapOf<String, String>()
            stateJson.optJSONObject("devicePlatforms")?.let { dp ->
                val keys = dp.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = dp.optString(k)
                    if (v.isNotBlank()) devicePlatforms[k] = v
                }
            }

            val blobMap = mutableMapOf<String, String>()
            val blobSizeMap = mutableMapOf<String, Long>()
            val remoteBlobs = stateJson.optJSONArray("blobs") ?: JSONArray()
            for (i in 0 until remoteBlobs.length()) {
                val b = remoteBlobs.getJSONObject(i)
                if (b.optString("status") == "confirmed" && b.optString("driveFileId").isNotEmpty()) {
                    val bSha = b.getString("sha256")
                    blobMap[bSha] = b.getString("driveFileId")
                    blobSizeMap[bSha] = b.optLong("bytes", 0L)
                }
            }
            val revMap = mutableMapOf<String, JSONObject>()
            val remoteRevs = stateJson.optJSONArray("revisions") ?: JSONArray()
            for (i in 0 until remoteRevs.length()) {
                val r = remoteRevs.getJSONObject(i)
                revMap[r.getString("revisionId")] = r
            }

            val catAfter = loadCatalog()
            val localProjsArr = catAfter.getJSONArray("projects")
            val localRevsMap = catAfter.getJSONObject("revisions")
            val localIndexById = mutableMapOf<String, Int>()
            for (i in 0 until localProjsArr.length()) {
                localIndexById[localProjsArr.getJSONObject(i).getString("projectId")] = i
            }

            data class PullPlanItem(
                val pid: String,
                val mod: String,
                val headRevId: String,
                val existingIdx: Int?,
                val fullManifest: JSONObject,
                val title: String,
                val stateSha: String,
                val assetsArr: JSONArray,
            )

            var pulled = 0
            val pullPlan = mutableListOf<PullPlanItem>()
            val seenDownloadShas = mutableSetOf<String>()
            var totalDownloadBytes = 0L
            var totalDownloadFiles = 0

            val remoteProjects = stateJson.optJSONArray("projects") ?: JSONArray()
            val remoteProjectIds = mutableSetOf<String>()
            for (i in 0 until remoteProjects.length()) {
                val pid = remoteProjects.getJSONObject(i).optString("projectId")
                if (pid.isNotEmpty()) remoteProjectIds.add(pid)
            }

            val remoteTombstoneMs = mutableMapOf<String, Long>()
            stateJson.optJSONArray("tombstones")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val t = arr.getJSONObject(i)
                    remoteTombstoneMs[t.optString("entityId")] =
                        runCatching { Instant.parse(t.optString("purgedAt")).toEpochMilli() }.getOrDefault(System.currentTimeMillis())
                }
            }

            var promoted = 0
            // Conflitos antigos no coordenador: nada de cópias. A versão editada por último vira o head e o resto sai.
            for (i in 0 until remoteProjects.length()) {
                checkCancelled()
                val rp = remoteProjects.getJSONObject(i)
                val pid = rp.optString("projectId")
                val mod = rp.optString("moduleId", "music-studio")
                val headRevId = rp.optString("headRevisionId")
                val chArr = rp.optJSONArray("conflictHeads")
                if (pid.isEmpty() || rp.optString("lifecycle", "ACTIVE") != "ACTIVE" || chArr == null || chArr.length() == 0) continue
                runCatching {
                    var newestRev = headRevId
                    var newestAt = revMap[headRevId]?.optLong("editedAtMs", 0L) ?: 0L
                    for (cIdx in 0 until chArr.length()) {
                        val cRev = chArr.optString(cIdx)
                        val at = revMap[cRev]?.optLong("editedAtMs", 0L) ?: 0L
                        if (cRev.isNotEmpty() && at > newestAt) {
                            newestRev = cRev
                            newestAt = at
                        }
                    }
                    if (newestRev != headRevId) {
                        val cMeta = revMap[newestRev]
                        val cDriveId = cMeta?.optString("driveFileId").orEmpty()
                        val cManifest = if (cDriveId.isNotEmpty()) JSONObject(String(downloadDriveFile(cDriveId), Charsets.UTF_8)) else cMeta
                        val cStateSha = cManifest?.optJSONObject("stateObject")?.optString("sha256").orEmpty()
                        val cStateBytes = if (cStateSha.isEmpty()) null else getBlob(cStateSha) ?: blobMap[cStateSha]?.let { fid ->
                            downloadDriveFile(fid, cStateSha).also { putBlob(it) }
                        }
                        if (cManifest != null && cStateBytes != null) {
                            val title = revMap[headRevId]?.optString("title").orEmpty().ifBlank { cManifest.optString("title").ifBlank { "Projeto" } }
                            commitContentAsHead(
                                sess, catAfter, ns, gen, mod, pid, title, cStateBytes,
                                cManifest.optJSONArray("assets") ?: JSONArray(), headRevId, newestAt,
                            )?.let { promoted++ }
                        }
                    }
                    for (cIdx in 0 until chArr.length()) chArr.optString(cIdx).takeIf { it.isNotEmpty() }?.let { clearRemoteConflict(sess, pid, it) }
                }.onFailure { if (it is CancellationException) throw it }
            }
            pushed += promoted
            val refreshedState = if (promoted > 0) runCatching { fetchRemoteState(sess) }.getOrNull() else null
            if (refreshedState != null) {
                remoteProjects.let { arr -> for (k in arr.length() - 1 downTo 0) arr.remove(k) }
                refreshedState.optJSONArray("projects")?.let { arr -> for (k in 0 until arr.length()) remoteProjects.put(arr.get(k)) }
                refreshedState.optJSONArray("revisions")?.let { arr ->
                    for (k in 0 until arr.length()) {
                        val r = arr.getJSONObject(k)
                        revMap[r.getString("revisionId")] = r
                    }
                }
            }

            for (i in 0 until remoteProjects.length()) {
                checkCancelled()
                val rp = remoteProjects.getJSONObject(i)
                val pid = rp.optString("projectId")
                val mod = rp.optString("moduleId", "music-studio")
                val lifecycle = rp.optString("lifecycle", "ACTIVE")
                val headRevId = rp.optString("headRevisionId")
                if (pid.isEmpty()) continue
                if (lifecycle == "TRASHED" || lifecycle == "PURGED") {
                    val existingIdxDel = localIndexById[pid]
                    if (existingIdxDel != null) {
                        val obj = localProjsArr.getJSONObject(existingIdxDel)
                        val changed = obj.optString("lifecycle") != lifecycle
                        obj.put("lifecycle", lifecycle)
                        obj.put("syncState", if (lifecycle == "PURGED") "purged" else "trashed")
                        if (lifecycle == "TRASHED") {
                            val deletedAt = rp.optLong("deletedAtMs", System.currentTimeMillis())
                            addLocalTrashEntry(
                                cat = catAfter,
                                projectId = pid,
                                moduleId = mod,
                                title = obj.optString("title", pid),
                                lastRevisionId = obj.optString("headRevisionId"),
                                deletedAtMs = deletedAt,
                                purgeAfterMs = rp.optLong("purgeAfterMs", 0L),
                                estimatedBytes = obj.optLong("estimatedBytes", 0L),
                            )
                            // Excluído em outro aparelho e sem edição posterior aqui: sai deste aparelho também
                            // (Restaurar na Lixeira traz de volta). Editado depois: fica e volta na próxima sincronização.
                            val local = candidateFor(pid, mod)
                            if (local != null &&
                                CloudSyncDuplicates.decideLastWriterWins(local.editedAtMs, deletedAt + 1L) != "incoming"
                            ) {
                                materializedDirFor(pid, mod)?.takeIf { it.isDirectory }?.deleteRecursively()
                                forgetDisk(pid)
                            }
                        } else {
                            removeLocalTrashEntry(catAfter, pid)
                            addLocalTombstone(catAfter, pid, remoteTombstoneMs[pid] ?: System.currentTimeMillis())
                        }
                        if (changed) pulled++
                    }
                    continue
                }
                if (lifecycle != "ACTIVE" || headRevId.isEmpty()) continue

                val existingIdx = localIndexById[pid]
                val existingObj = existingIdx?.let { localProjsArr.getJSONObject(it) }
                val existingHead = existingObj?.optString("headRevisionId").orEmpty()
                val existingState = existingObj?.optString("syncState").orEmpty()
                val existingLifecycle = existingObj?.optString("lifecycle", "ACTIVE") ?: "ACTIVE"
                if (existingLifecycle != "ACTIVE") {
                    // Exclusão local ainda não confirmada na nuvem: não ressuscita o projeto.
                    if (existingState in setOf("queued", "purgePending")) continue
                    // Restaurado em outro aparelho: volta a ficar ativo aqui.
                    removeLocalTrashEntry(catAfter, pid)
                }
                // Tirado só deste aparelho: a nuvem guarda, mas não baixa de novo até o usuário pedir.
                if (existingObj?.optBoolean("deviceRemoved", false) == true) continue
                val localMaterialized = isProjectMaterializedLocally(pid, mod)
                val diskRev = diskRevisionOf(pid)
                val diskMatchesHead = diskRev == null || diskRev.isEmpty() && existingHead == headRevId || diskRev == headRevId
                if (existingHead == headRevId && localMaterialized && existingState == "synced" &&
                    existingLifecycle == "ACTIVE" && diskMatchesHead
                ) continue
                val revMeta = revMap[headRevId] ?: continue

                val manifestDriveId = revMeta.optString("driveFileId")
                val fullManifest = if (manifestDriveId.isNotEmpty()) {
                    JSONObject(String(downloadDriveFile(manifestDriveId), Charsets.UTF_8))
                } else {
                    revMeta
                }
                val title = fullManifest.optString("title").ifBlank { "Projeto $mod" }
                val stateSha = fullManifest.optJSONObject("stateObject")?.optString("sha256").orEmpty()
                if (stateSha.isEmpty()) continue

                val aArr = fullManifest.optJSONArray("assets") ?: JSONArray()
                for (a in 0 until aArr.length()) {
                    val ao = aArr.getJSONObject(a)
                    val aSha = ao.optString("sha256")
                    if (aSha.isNotEmpty() && getBlobFile(aSha) == null && blobMap.containsKey(aSha) && seenDownloadShas.add(aSha)) {
                        val expectedLen = ao.optLong("bytes", 0L).takeIf { it > 0L } ?: (blobSizeMap[aSha] ?: 0L)
                        totalDownloadBytes += expectedLen
                        totalDownloadFiles++
                    }
                }
                pullPlan.add(PullPlanItem(pid, mod, headRevId, existingIdx, fullManifest, title, stateSha, aArr))
            }

            val downloadSpeed = AndroidSpeedTracker()
            var downloadedTotal = 0L
            var downloadedFileIdx = 0

            for (item in pullPlan) {
                checkCancelled()
                val stateBytes = getBlob(item.stateSha) ?: run {
                    val fid = blobMap[item.stateSha] ?: error("Blob de estado ausente no Drive: ${item.stateSha.take(12)}")
                    downloadDriveFile(fid, item.stateSha).also { putBlob(it) }
                }

                var totalBytes = stateBytes.size.toLong()
                val materializedAssets = mutableListOf<Pair<String, File>>()
                val blobFilesBySha = mutableMapOf<String, File>()
                for (a in 0 until item.assetsArr.length()) {
                    checkCancelled()
                    val ao = item.assetsArr.getJSONObject(a)
                    val aSha = ao.optString("sha256")
                    if (aSha.isEmpty()) continue
                    var blobFile = getBlobFile(aSha)
                    val assetLen: Long
                    if (blobFile == null) {
                        val fid = blobMap[aSha] ?: continue
                        downloadedFileIdx++
                        val fileNumber = downloadedFileIdx
                        val (dlFile, dlBytes) = downloadDriveFileToBlob(
                            driveFileId = fid,
                            expectedSha256 = aSha,
                            onBytesReceived = { delta ->
                                downloadedTotal += delta
                                val denom = maxOf(totalDownloadBytes, downloadedTotal)
                                val pct = if (denom > 0L) downloadedTotal * 100f / denom else 100f
                                reportProgress(
                                    phase = "Baixando do Google Drive",
                                    detail = "\"${item.title}\" · arquivo $fileNumber/${totalDownloadFiles.coerceAtLeast(1)}",
                                    percent = pct,
                                    bytesTransferred = downloadedTotal,
                                    totalBytes = denom,
                                    speed = downloadSpeed,
                                )
                            },
                        )
                        blobFile = dlFile
                        assetLen = dlBytes
                    } else {
                        assetLen = blobFile.length()
                    }
                    totalBytes += assetLen
                    val origName = ao.optString("originalName").ifBlank { "${aSha.take(12)}.bin" }
                    materializedAssets.add(origName to blobFile)
                    blobFilesBySha[aSha] = blobFile
                }

                localRevsMap.put(item.headRevId, item.fullManifest)
                val entry = JSONObject()
                    .put("projectId", item.pid)
                    .put("moduleId", item.mod)
                    .put("title", item.title)
                    .put("lifecycle", "ACTIVE")
                    .put("syncState", "synced")
                    .put("headRevisionId", item.headRevId)
                    .put("updatedAt", item.fullManifest.optString("createdAt", Instant.now().toString()))
                    .put("estimatedBytes", totalBytes)
                val targetIdx = localIndexById[item.pid]
                if (targetIdx != null) {
                    localProjsArr.put(targetIdx, entry)
                } else {
                    localIndexById[item.pid] = localProjsArr.length()
                    localProjsArr.put(entry)
                }

                materializeProjectLocal(item.pid, item.mod, stateBytes, materializedAssets, blobFilesBySha)
                recordMaterialized(item.pid, item.mod, item.headRevId)
                pulled++
                saveCatalog(catAfter)
            }
            saveCatalog(catAfter)

            // 3. Cópias por plataforma de versões anteriores (`-android`, `-desktop`, `-web`...): voltam a ser um só projeto.
            val cleaned = runCatching { consolidateDuplicateCopies(sess, ns, gen) }.getOrDefault(0)

            val quota = runCatching { fetchDriveQuota() }.getOrNull()
            // Sincronização completa = todos os projetos protegidos no Drive: atualiza também o "último backup".
            val nowMs = System.currentTimeMillis()
            val cfg = loadAutoBackupConfig()
            saveAutoBackupConfig(cfg.copy(lastSyncAtMs = nowMs, lastBackupAtMs = nowMs))
            return AndroidSyncResult(
                pushedProjects = pushed,
                pulledProjects = pulled,
                remoteCursor = remoteCursor,
                quota = quota,
                cleanedDuplicates = cleaned,
            )
        } finally {
            flushFileHashes()
            _isRunning.value = false
            reportProgress("Concluído", "", 100f, 0L, 0L, isActive = false)
            syncLock.unlock()
        }
    }

    fun backupNowToCloud(): AndroidCloudBackupResult {
        val sync = syncNow()
        val now = System.currentTimeMillis()
        val cfg = loadAutoBackupConfig()
        saveAutoBackupConfig(cfg.copy(lastBackupAtMs = now, lastSyncAtMs = now))
        val activeCount = listProjects().count { it.lifecycle == "ACTIVE" }
        return AndroidCloudBackupResult(
            pushedProjects = sync.pushedProjects,
            pulledProjects = sync.pulledProjects,
            totalActiveProjects = activeCount,
            quota = sync.quota,
            cleanedDuplicates = sync.cleanedDuplicates,
        )
    }

    fun isAutoBackupDue(isUnmeteredNetwork: Boolean, nowMs: Long = System.currentTimeMillis()): Boolean {
        val sess = currentSession ?: return false
        if (sess.deletionPending) return false
        val cfg = loadAutoBackupConfig()
        if (cfg.wifiOnly && !isUnmeteredNetwork) return false
        val elapsed = nowMs - maxOf(cfg.lastBackupAtMs, cfg.lastSyncAtMs)
        return when (cfg.schedule) {
            "on_open" -> elapsed >= 5L * 60L * 1000L // evita repetição em menos de 5 min
            "daily" -> elapsed >= 24L * 3600L * 1000L
            "weekly" -> elapsed >= 7L * 24L * 3600L * 1000L
            "on_change" -> listProjects().any { it.syncState == "queued" }
            else -> false
        }
    }

    fun runAutoBackupIfDue(isUnmeteredNetwork: Boolean): Boolean {
        if (!isAutoBackupDue(isUnmeteredNetwork)) return false
        return runCatching {
            syncNow()
            true
        }.getOrDefault(false)
    }

    fun logoutThisDevice() {
        cachedGoogleToken = null
        cachedGoogleTokenExpiresAtMs = 0L
        saveSession(null)
    }

    fun putBlob(bytes: ByteArray): Pair<String, Int> {
        val sha = CanonicalJson.sha256Hex(bytes)
        val f = File(blobsDir, sha)
        if (!f.exists()) atomicWrite(f, bytes)
        return sha to bytes.size
    }

    fun getBlob(sha256: String): ByteArray? {
        val f = File(blobsDir, sha256)
        return if (f.exists()) f.readBytes() else null
    }

    fun saveProjectLocal(
        moduleId: String,
        title: String,
        state: JSONObject,
        assets: List<Triple<String, String, ByteArray>> = emptyList(),
        projectId: String = UUID.randomUUID().toString(),
        assetOriginalNames: List<String?> = emptyList(),
    ): String {
        val caps = CloudSyncConstants.REGISTERED_MODULES[moduleId] ?: error("Módulo não registrado: $moduleId")
        val existingHead = listProjects().firstOrNull { it.projectId == projectId }?.headRevisionId
        val stateBytes = CanonicalJson.serialize(state).toByteArray(Charsets.UTF_8)
        val (stateSha, stateLen) = putBlob(stateBytes)
        val assetsArr = JSONArray()
        var totalBytes = stateLen.toLong()
        for ((idx, triple) in assets.withIndex()) {
            val (role, mime, data) = triple
            val (sha, len) = putBlob(data)
            totalBytes += len
            val obj = JSONObject()
                .put("assetId", UUID.randomUUID().toString())
                .put("sha256", sha)
                .put("bytes", len)
                .put("mime", mime)
                .put("role", role)
                .put("required", true)
            assetOriginalNames.getOrNull(idx)?.takeIf { it.isNotBlank() }?.let { obj.put("originalName", File(it).name) }
            assetsArr.put(obj)
        }
        val revId = UUID.randomUUID().toString()
        val nowIso = Instant.now().toString()
        val parents = JSONArray().apply { if (!existingHead.isNullOrEmpty()) put(existingHead) }
        val manifest = JSONObject()
            .put("format", "slt.project")
            .put("schemaVersion", 1)
            .put("projectId", projectId)
            .put("moduleId", moduleId)
            .put("moduleSchemaVersion", 1)
            .put("title", title.take(256))
            .put("createdAt", nowIso)
            .put("revisionId", revId)
            .put("parents", parents)
            .put("authorDeviceId", currentSession?.deviceId ?: UUID.randomUUID().toString())
            .put("stateObject", JSONObject().put("sha256", stateSha).put("bytes", stateLen))
            .put("assets", assetsArr)
            .put("requiredCapabilities", JSONArray(listOf(caps.first())))
            .put("optionalCapabilities", JSONArray(caps.drop(1)))
            .put("extensions", JSONObject())

        val cat = loadCatalog()
        cat.getJSONObject("revisions").put(revId, manifest)
        val projs = cat.getJSONArray("projects")
        val updatedProjs = JSONArray()
        for (i in 0 until projs.length()) {
            val p = projs.getJSONObject(i)
            if (p.getString("projectId") != projectId) updatedProjs.put(p)
        }
        updatedProjs.put(
            JSONObject()
                .put("projectId", projectId)
                .put("moduleId", moduleId)
                .put("title", title.take(256))
                .put("lifecycle", "ACTIVE")
                .put("syncState", if (currentSession != null) "queued" else "localOnly")
                .put("headRevisionId", revId)
                .put("updatedAt", nowIso)
                .put("estimatedBytes", totalBytes),
        )
        cat.put("projects", updatedProjs)
        saveCatalog(cat)
        return projectId
    }

    fun listProjects(moduleFilter: String? = null): List<AndroidCloudProject> {
        val cat = loadCatalog()
        val arr = cat.getJSONArray("projects")
        val out = mutableListOf<AndroidCloudProject>()
        for (i in 0 until arr.length()) {
            val p = arr.getJSONObject(i)
            val lc = p.optString("lifecycle", "ACTIVE")
            if (lc == "PURGED") continue
            val mod = p.getString("moduleId")
            if (moduleFilter != null && mod != moduleFilter) continue
            out.add(
                AndroidCloudProject(
                    projectId = p.getString("projectId"),
                    moduleId = mod,
                    title = p.getString("title"),
                    lifecycle = lc,
                    syncState = p.optString("syncState", "localOnly"),
                    headRevisionId = p.optString("headRevisionId").takeIf { it.isNotEmpty() },
                    updatedAt = p.optString("updatedAt"),
                    estimatedBytes = p.optLong("estimatedBytes", 0L),
                    onDevice = !p.optBoolean("deviceRemoved", false),
                ),
            )
        }
        return out
    }

    /**
     * Apaga só a cópia deste aparelho de um projeto que já está no SLT Cloud. A nuvem, os outros aparelhos e
     * a Lixeira não mudam; o projeto aparece como "Só na nuvem" e pode ser baixado de novo com [downloadToDevice].
     * Devolve `false` se o projeto ainda não tem cópia confirmada na nuvem (aí só a Lixeira é segura).
     */
    fun removeFromDevice(projectId: String): Boolean {
        val cat = loadCatalog()
        val projs = cat.getJSONArray("projects")
        var target: JSONObject? = null
        for (i in 0 until projs.length()) {
            val p = projs.getJSONObject(i)
            if (p.getString("projectId") == projectId) target = p
        }
        val p = target ?: return false
        if (p.optString("lifecycle", "ACTIVE") != "ACTIVE") return false
        if (p.optString("headRevisionId").isEmpty() || p.optString("syncState") !in setOf("synced", "remoteOnly")) return false
        val mod = p.getString("moduleId")
        materializedDirFor(projectId, mod)?.takeIf { it.isDirectory }?.deleteRecursively()
        p.put("deviceRemoved", true)
        p.put("syncState", "remoteOnly")
        saveCatalog(cat)
        forgetDisk(projectId)
        return true
    }

    /**
     * "Do SLT Cloud também" a partir da lista de um estúdio: manda o projeto à Lixeira de 90 dias (sai de todos os
     * aparelhos na próxima sincronização) e apaga a cópia deste aparelho, para ele sumir da lista do estúdio na hora.
     */
    fun moveToTrashAndRemoveLocal(projectId: String) {
        val mod = loadCatalog().getJSONArray("projects").let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it) }.firstOrNull { it.getString("projectId") == projectId }?.getString("moduleId")
        }
        moveToTrash(projectId)
        if (mod != null) materializedDirFor(projectId, mod)?.takeIf { it.isDirectory }?.deleteRecursively()
        forgetDisk(projectId)
    }

    /** O projeto como o SLT Cloud o conhece (ativo), para a pergunta de exclusão dos estúdios. */
    fun activeProject(projectId: String): AndroidCloudProject? =
        listProjects().firstOrNull { it.projectId == projectId && it.lifecycle == "ACTIVE" }

    /** Volta a baixar neste aparelho um projeto tirado com [removeFromDevice] (na próxima sincronização). */
    fun downloadToDevice(projectId: String) {
        val cat = loadCatalog()
        val projs = cat.getJSONArray("projects")
        for (i in 0 until projs.length()) {
            val p = projs.getJSONObject(i)
            if (p.getString("projectId") == projectId && p.optBoolean("deviceRemoved", false)) {
                p.remove("deviceRemoved")
                p.put("syncState", "synced")
            }
        }
        saveCatalog(cat)
    }

    fun listTrash(moduleFilter: String? = null): List<AndroidCloudTrashItem> {
        val cat = loadCatalog()
        val arr = cat.getJSONArray("trash")
        val out = mutableListOf<AndroidCloudTrashItem>()
        for (i in 0 until arr.length()) {
            val t = arr.getJSONObject(i)
            val mod = t.getString("moduleId")
            if (moduleFilter != null && mod != moduleFilter) continue
            out.add(
                AndroidCloudTrashItem(
                    projectId = t.getString("projectId"),
                    moduleId = mod,
                    title = t.getString("title"),
                    deletedAtMs = t.getLong("deletedAtMs"),
                    purgeAfterMs = t.getLong("purgeAfterMs"),
                    lifecycle = t.optString("lifecycle", "TRASHED"),
                    estimatedBytes = t.optLong("estimatedBytes", 0L),
                ),
            )
        }
        return out
    }

    fun moveToTrash(projectId: String) {
        val cat = loadCatalog()
        val nowMs = System.currentTimeMillis()
        val purgeAfterMs = CloudSyncConstants.computeTrashPurgeAfter(nowMs)
        val projs = cat.getJSONArray("projects")
        var target: JSONObject? = null
        for (i in 0 until projs.length()) {
            val p = projs.getJSONObject(i)
            if (p.getString("projectId") == projectId) {
                p.put("lifecycle", "TRASHED")
                p.put("syncState", if (currentSession != null) "queued" else "trashed")
                target = p
            }
        }
        val t = target ?: return
        cat.getJSONArray("trash").put(
            JSONObject()
                .put("projectId", projectId)
                .put("moduleId", t.getString("moduleId"))
                .put("title", t.getString("title"))
                .put("lastRevisionId", t.optString("headRevisionId"))
                .put("deletedAt", Instant.ofEpochMilli(nowMs).toString())
                .put("deletedAtMs", nowMs)
                .put("purgeAfter", Instant.ofEpochMilli(purgeAfterMs).toString())
                .put("purgeAfterMs", purgeAfterMs)
                .put("lifecycle", "TRASHED")
                .put("generation", currentSession?.generation ?: 1)
                .put("estimatedBytes", t.optLong("estimatedBytes", 0L)),
        )
        saveCatalog(cat)
    }

    fun restoreFromTrash(projectId: String) {
        val cat = loadCatalog()
        val nowMs = System.currentTimeMillis()
        val trash = cat.getJSONArray("trash")
        val nextTrash = JSONArray()
        var restored = false
        for (i in 0 until trash.length()) {
            val t = trash.getJSONObject(i)
            if (t.getString("projectId") == projectId && !CloudSyncConstants.isTrashExpired(t.getLong("purgeAfterMs"), nowMs)) {
                restored = true
            } else {
                nextTrash.put(t)
            }
        }
        if (!restored) return
        cat.put("trash", nextTrash)
        val projs = cat.getJSONArray("projects")
        for (i in 0 until projs.length()) {
            val p = projs.getJSONObject(i)
            if (p.getString("projectId") == projectId) {
                p.put("lifecycle", "ACTIVE")
                // A restauração na nuvem é enviada na próxima sincronização (sem rede na thread da tela).
                p.put("syncState", if (currentSession != null) "restorePending" else "localOnly")
            }
        }
        saveCatalog(cat)
    }

    fun purgeFromTrash(projectId: String) {
        val cat = loadCatalog()
        val trash = cat.getJSONArray("trash")
        val nextTrash = JSONArray()
        for (i in 0 until trash.length()) {
            val t = trash.getJSONObject(i)
            if (t.getString("projectId") != projectId) nextTrash.put(t)
        }
        cat.put("trash", nextTrash)
        val projs = cat.getJSONArray("projects")
        for (i in 0 until projs.length()) {
            val p = projs.getJSONObject(i)
            if (p.getString("projectId") == projectId) {
                p.put("lifecycle", "PURGED")
                p.put("syncState", if (currentSession != null && p.optString("syncState") != "localOnly") "purgePending" else "purged")
            }
        }
        cat.getJSONArray("tombstones").put(
            JSONObject()
                .put("entityId", projectId)
                .put("entityKind", "project")
                .put("generation", currentSession?.generation ?: 1)
                .put("sequence", 0)
                .put("purgedAt", Instant.now().toString()),
        )
        saveCatalog(cat)
    }

    fun exportPortableBackupBytes(password: String? = null, includeTrash: Boolean = false): Triple<ByteArray, String, Int> {
        val cat = loadCatalog()
        val projsOut = JSONArray()
        val revsOut = JSONArray()
        val objects = linkedMapOf<String, ByteArray>()
        val revsMap = cat.getJSONObject("revisions")
        val projs = cat.getJSONArray("projects")
        for (i in 0 until projs.length()) {
            val p = projs.getJSONObject(i)
            val lc = p.optString("lifecycle", "ACTIVE")
            if (lc == "PURGED" || (lc == "TRASHED" && !includeTrash)) continue
            projsOut.put(p)
            val head = p.optString("headRevisionId")
            if (head.isNotEmpty() && revsMap.has(head)) {
                val rev = revsMap.getJSONObject(head)
                revsOut.put(rev)
                val stateSha = rev.getJSONObject("stateObject").getString("sha256")
                objects[stateSha] = getBlob(stateSha) ?: error("Blob de estado ausente: $stateSha")
                val assets = rev.optJSONArray("assets") ?: JSONArray()
                for (aIdx in 0 until assets.length()) {
                    val sha = assets.getJSONObject(aIdx).getString("sha256")
                    objects[sha] = getBlob(sha) ?: error("Asset ausente: $sha")
                }
            }
        }
        val (bytes, sha, _) = PortableBackupCodec.create(
            kind = "full",
            projects = projsOut,
            revisions = revsOut,
            objects = objects,
            settings = cat.getJSONArray("settings"),
            trash = if (includeTrash) cat.getJSONArray("trash") else JSONArray(),
            tombstones = cat.getJSONArray("tombstones"),
            password = password,
        )
        return Triple(bytes, sha, projsOut.length())
    }

    fun importPortableBackupBytes(archiveBytes: ByteArray, password: String? = null, copyOnConflict: Boolean = true): Int {
        val verified = PortableBackupCodec.readAndVerify(archiveBytes, password)
        for ((_, data) in verified.objects) putBlob(data)
        val revs = verified.manifest.optJSONArray("revisions") ?: JSONArray()
        val revById = mutableMapOf<String, JSONObject>()
        for (i in 0 until revs.length()) {
            val r = revs.getJSONObject(i)
            revById[r.getString("revisionId")] = r
        }
        val existingIds = listProjects().map { it.projectId }.toSet()
        val projs = verified.manifest.optJSONArray("projects") ?: JSONArray()
        var imported = 0
        for (i in 0 until projs.length()) {
            val p = projs.getJSONObject(i)
            val head = p.optString("headRevisionId")
            val rev = revById[head] ?: continue
            val origId = p.getString("projectId")
            val newCopy = existingIds.contains(origId) && copyOnConflict
            val targetId = if (newCopy) UUID.randomUUID().toString() else origId
            val stateSha = rev.getJSONObject("stateObject").getString("sha256")
            val stateObj = JSONObject(String(verified.objects[stateSha]!!, Charsets.UTF_8))
            val assetsList = mutableListOf<Triple<String, String, ByteArray>>()
            val aArr = rev.optJSONArray("assets") ?: JSONArray()
            for (a in 0 until aArr.length()) {
                val ao = aArr.getJSONObject(a)
                val sha = ao.getString("sha256")
                assetsList.add(Triple(ao.optString("role", "media"), ao.optString("mime", "application/octet-stream"), verified.objects[sha]!!))
            }
            val title = rev.optString("title", "Projeto importado")
            val modId = rev.getString("moduleId")
            saveProjectLocal(
                moduleId = modId,
                title = if (newCopy) "$title (importado)" else title,
                state = stateObj,
                assets = assetsList,
                projectId = targetId,
            )
            val matAssets = mutableListOf<Pair<String, File>>()
            val matBySha = mutableMapOf<String, File>()
            for (a in 0 until aArr.length()) {
                val ao = aArr.getJSONObject(a)
                val sha = ao.getString("sha256")
                val bf = getBlobFile(sha) ?: continue
                matBySha[sha] = bf
                matAssets.add(ao.optString("originalName").ifBlank { "${sha.take(12)}.bin" } to bf)
            }
            runCatching {
                materializeProjectLocal(
                    projectId = targetId,
                    moduleId = modId,
                    stateBytes = verified.objects[stateSha]!!,
                    materializedAssets = matAssets,
                    blobFilesBySha = matBySha,
                )
            }
            imported++
        }
        return imported
    }

    private fun ensureJsonBlobUploaded(sess: AndroidCloudSession, ns: String, gen: Int, sha: String, bytes: ByteArray) {
        val opId = UUID.randomUUID().toString()
        val blobReqs = JSONArray().put(JSONObject().put("sha256", sha).put("bytes", bytes.size))
        val reserveConn = (URL("$apiBase/api/cloud-sync/v1/blobs/reserve").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer ${sess.sessionToken}")
            setRequestProperty("Content-Type", "application/json")
            connectTimeout = 20_000
            readTimeout = 30_000
        }
        reserveConn.outputStream.use {
            it.write(JSONObject().put("opId", opId).put("generation", gen).put("blobs", blobReqs).toString().toByteArray(Charsets.UTF_8))
        }
        if (reserveConn.responseCode !in 200..299) error("Falha ao reservar estado JSON (HTTP ${reserveConn.responseCode}).")
        val resArr = JSONObject(reserveConn.inputStream.bufferedReader().readText()).getJSONArray("reservations")
        if (resArr.length() == 0) return
        val rObj = resArr.getJSONObject(0)
        if (rObj.optBoolean("alreadyUploaded", false)) return
        val driveFileId = rObj.optString("driveFileId")
        val driveName = rObj.optString("driveName")
        val appProps = JSONObject()
            .put("sltNamespace", ns)
            .put("kind", "blob")
            .put("schema", "1")
            .put("opaqueId", sha)
            .put("gen", gen.toString())
            .put("hash", sha)
        val uploadedId = uploadDriveObject(
            preallocatedFileId = driveFileId.ifBlank { null },
            name = driveName,
            mimeType = "application/json",
            contentBytes = bytes,
            appProperties = appProps,
        )
        val confirmConn = (URL("$apiBase/api/cloud-sync/v1/blobs/confirm").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer ${sess.sessionToken}")
            setRequestProperty("Content-Type", "application/json")
            connectTimeout = 20_000
            readTimeout = 30_000
        }
        confirmConn.outputStream.use {
            it.write(JSONObject().put("sha256", sha).put("driveFileId", uploadedId).toString().toByteArray(Charsets.UTF_8))
        }
        if (confirmConn.responseCode !in 200..299) error("Falha ao confirmar estado JSON (HTTP ${confirmConn.responseCode}).")
    }

    private fun clearRemoteConflict(sess: AndroidCloudSession, projectId: String, conflictHead: String) {
        runCatching {
            val conn = (URL("$apiBase/api/cloud-sync/v1/conflicts/clear").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Authorization", "Bearer ${sess.sessionToken}")
                setRequestProperty("Content-Type", "application/json")
                connectTimeout = 15_000
                readTimeout = 20_000
            }
            conn.outputStream.use {
                it.write(JSONObject().put("projectId", projectId).put("conflictHead", conflictHead).toString().toByteArray(Charsets.UTF_8))
            }
            conn.responseCode
        }
    }

    private fun postJson(sess: AndroidCloudSession, path: String, body: JSONObject, idempotencyKey: String? = null): Pair<Int, JSONObject?> {
        val conn = (URL("$apiBase$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer ${sess.sessionToken}")
            setRequestProperty("Content-Type", "application/json")
            if (idempotencyKey != null) setRequestProperty("Idempotency-Key", idempotencyKey)
            connectTimeout = 20_000
            readTimeout = 60_000
        }
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val json = runCatching { stream?.bufferedReader()?.readText()?.let { JSONObject(it) } }.getOrNull()
        return code to json
    }

    private fun addLocalTrashEntry(
        cat: JSONObject,
        projectId: String,
        moduleId: String,
        title: String,
        lastRevisionId: String,
        deletedAtMs: Long,
        purgeAfterMs: Long,
        estimatedBytes: Long,
    ) {
        val trash = cat.optJSONArray("trash") ?: JSONArray().also { cat.put("trash", it) }
        val purgeAt = if (purgeAfterMs > 0L) purgeAfterMs else CloudSyncConstants.computeTrashPurgeAfter(deletedAtMs)
        val entry = JSONObject()
            .put("projectId", projectId)
            .put("moduleId", moduleId)
            .put("title", title)
            .put("lastRevisionId", lastRevisionId)
            .put("deletedAt", Instant.ofEpochMilli(deletedAtMs).toString())
            .put("deletedAtMs", deletedAtMs)
            .put("purgeAfter", Instant.ofEpochMilli(purgeAt).toString())
            .put("purgeAfterMs", purgeAt)
            .put("lifecycle", "TRASHED")
            .put("generation", currentSession?.generation ?: 1)
            .put("estimatedBytes", estimatedBytes)
        for (i in 0 until trash.length()) {
            if (trash.getJSONObject(i).optString("projectId") == projectId) {
                trash.put(i, entry)
                return
            }
        }
        trash.put(entry)
    }

    /** Quando cada projeto foi excluído (Lixeira ou de vez); sem registro, vale a data da última versão conhecida. */
    private fun deletionTimes(cat: JSONObject): Map<String, Long> {
        val out = mutableMapOf<String, Long>()
        cat.optJSONArray("projects")?.let { arr ->
            for (i in 0 until arr.length()) {
                val p = arr.getJSONObject(i)
                val ms = runCatching { Instant.parse(p.optString("updatedAt")).toEpochMilli() }.getOrDefault(0L)
                out[p.optString("projectId")] = ms
            }
        }
        cat.optJSONArray("trash")?.let { arr ->
            for (i in 0 until arr.length()) {
                val t = arr.getJSONObject(i)
                out[t.optString("projectId")] = t.optLong("deletedAtMs", 0L)
            }
        }
        cat.optJSONArray("tombstones")?.let { arr ->
            for (i in 0 until arr.length()) {
                val t = arr.getJSONObject(i)
                val ms = runCatching { Instant.parse(t.optString("purgedAt")).toEpochMilli() }.getOrDefault(0L)
                val id = t.optString("entityId")
                out[id] = maxOf(out[id] ?: 0L, ms)
            }
        }
        return out
    }

    private fun removeLocalTombstone(cat: JSONObject, projectId: String) {
        val arr = cat.optJSONArray("tombstones") ?: return
        val next = JSONArray()
        for (i in 0 until arr.length()) {
            val t = arr.getJSONObject(i)
            if (t.optString("entityId") != projectId) next.put(t)
        }
        cat.put("tombstones", next)
    }

    private fun addLocalTombstone(cat: JSONObject, projectId: String, purgedAtMs: Long) {
        removeLocalTombstone(cat, projectId)
        val arr = cat.optJSONArray("tombstones") ?: JSONArray().also { cat.put("tombstones", it) }
        arr.put(
            JSONObject()
                .put("entityId", projectId)
                .put("entityKind", "project")
                .put("generation", currentSession?.generation ?: 1)
                .put("sequence", 0)
                .put("purgedAt", Instant.ofEpochMilli(purgedAtMs).toString()),
        )
    }

    /** Instante da edição de uma revisão: `extensions.editedAtMs` do manifesto, senão a data de criação. */
    private fun editedAtOf(manifest: JSONObject?, fallbackMs: Long = 0L): Long {
        if (manifest == null) return fallbackMs
        val ext = manifest.optJSONObject("extensions")?.optLong("editedAtMs", 0L) ?: 0L
        if (ext > 0L) return ext
        val top = manifest.optLong("editedAtMs", 0L)
        if (top > 0L) return top
        return runCatching { Instant.parse(manifest.optString("createdAt")).toEpochMilli() }.getOrDefault(fallbackMs)
    }

    private fun removeLocalTrashEntry(cat: JSONObject, projectId: String) {
        val trash = cat.optJSONArray("trash") ?: return
        val next = JSONArray()
        for (i in 0 until trash.length()) {
            val t = trash.getJSONObject(i)
            if (t.optString("projectId") != projectId) next.put(t)
        }
        cat.put("trash", next)
    }

    /**
     * Envia à nuvem as ações da Lixeira feitas neste aparelho (mover, restaurar, excluir de vez).
     * Antes desta versão a Lixeira do Android ficava só no aparelho e o projeto voltava no Pull.
     */
    private fun pushLifecycleOps(sess: AndroidCloudSession, gen: Int): Int {
        val cat = loadCatalog()
        val projs = cat.getJSONArray("projects")
        var done = 0
        for (i in 0 until projs.length()) {
            checkCancelled()
            val p = projs.getJSONObject(i)
            val pid = p.getString("projectId")
            val lc = p.optString("lifecycle", "ACTIVE")
            val st = p.optString("syncState")
            runCatching {
                when {
                    lc == "TRASHED" && st == "queued" -> {
                        val opId = UUID.randomUUID().toString()
                        val (code, res) = postJson(
                            sess,
                            "/api/cloud-sync/v1/commits",
                            JSONObject().put("kind", "trash").put("opId", opId).put("generation", gen).put("projectId", pid),
                            idempotencyKey = opId,
                        )
                        if (code in 200..299 || code == 404) {
                            p.put("syncState", "trashed")
                            if (res != null && code in 200..299) {
                                addLocalTrashEntry(
                                    cat, pid, p.getString("moduleId"), p.optString("title", pid), p.optString("headRevisionId"),
                                    res.optLong("deletedAtMs", System.currentTimeMillis()), res.optLong("purgeAfterMs", 0L),
                                    p.optLong("estimatedBytes", 0L),
                                )
                            }
                            done++
                        } else if (code == 409) {
                            p.put("syncState", "trashed")
                        }
                    }
                    st == "restorePending" -> {
                        val (code, res) = postJson(
                            sess,
                            "/api/cloud-sync/v1/trash/restore",
                            JSONObject().put("opId", UUID.randomUUID().toString()).put("generation", gen).put("projectIds", JSONArray().put(pid)),
                        )
                        if (code in 200..299) {
                            val restored = res?.optJSONArray("restored")
                            val ok = restored != null && (0 until restored.length()).any { restored.optString(it) == pid }
                            // Não existe na nuvem (projeto só local): reenvia como projeto normal.
                            p.put("syncState", if (ok) "synced" else "queued")
                            done++
                        }
                    }
                    lc == "PURGED" && st == "purgePending" -> {
                        val (code, _) = postJson(
                            sess,
                            "/api/cloud-sync/v1/trash/purge",
                            JSONObject().put("opId", UUID.randomUUID().toString()).put("generation", gen).put("projectIds", JSONArray().put(pid)),
                        )
                        if (code in 200..299 || code == 404) {
                            p.put("syncState", "purged")
                            done++
                        }
                    }
                }
            }.onFailure { if (it is CancellationException) throw it }
        }
        saveCatalog(cat)
        return done
    }

    private fun fetchRemoteState(sess: AndroidCloudSession): JSONObject {
        val stateConn = (URL("$apiBase/api/cloud-sync/v1/state").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer ${sess.sessionToken}")
            connectTimeout = 15_000
            readTimeout = 30_000
        }
        if (stateConn.responseCode !in 200..299) error("Falha ao consultar estado da nuvem (HTTP ${stateConn.responseCode}).")
        return JSONObject(stateConn.inputStream.bufferedReader().readText())
    }

    /**
     * Grava [stateBytes] + [assetsArr] (mídias já confirmadas no Drive) como a nova versão de [targetId], sobre
     * [parentHead], pela regra "a última alteração vale". Usado para juntar cópias antigas por plataforma e
     * resolver conflitos antigos: o projeto continua UM só. Devolve o novo head ou `null` se a nuvem já tinha
     * uma versão mais nova.
     */
    private fun commitContentAsHead(
        sess: AndroidCloudSession,
        cat: JSONObject,
        ns: String,
        gen: Int,
        moduleId: String,
        targetId: String,
        title: String,
        stateBytes: ByteArray,
        assetsArr: JSONArray,
        parentHead: String?,
        editedAtMs: Long,
    ): String? {
        val updatedStateBytes = applyTitleToStateJson(moduleId, stateBytes, targetId, title)
        val stateSha = CanonicalJson.sha256Hex(updatedStateBytes)
        putBlob(updatedStateBytes)
        ensureJsonBlobUploaded(sess, ns, gen, stateSha, updatedStateBytes)
        val stateObjRef = JSONObject().put("sha256", stateSha).put("bytes", updatedStateBytes.size)
        val revId = UUID.randomUUID().toString()
        val parents = JSONArray().apply { if (!parentHead.isNullOrEmpty()) put(parentHead) }
        val manifest = JSONObject()
            .put("format", "slt.project")
            .put("schemaVersion", 1)
            .put("projectId", targetId)
            .put("moduleId", moduleId)
            .put("moduleSchemaVersion", 1)
            .put("title", title)
            .put("createdAt", Instant.now().toString())
            .put("revisionId", revId)
            .put("parents", parents)
            .put("authorDeviceId", sess.deviceId)
            .put("stateObject", stateObjRef)
            .put("assets", assetsArr)
            .put("requiredCapabilities", JSONArray())
            .put("optionalCapabilities", JSONArray())
            .put("extensions", JSONObject().put("editedAtMs", editedAtMs))
        val manifestDriveFileId = uploadDriveObject(
            preallocatedFileId = null,
            name = "SLTC1.rev.$revId",
            mimeType = "application/json",
            contentBytes = CanonicalJson.serialize(manifest).toByteArray(Charsets.UTF_8),
            appProperties = JSONObject()
                .put("sltNamespace", ns)
                .put("kind", "rev")
                .put("schema", "1")
                .put("opaqueId", revId)
                .put("gen", gen.toString()),
        )
        val opId = UUID.randomUUID().toString()
        val (code, res) = postJson(
            sess,
            "/api/cloud-sync/v1/commits",
            JSONObject()
                .put("kind", "project")
                .put("opId", opId)
                .put("generation", gen)
                .put("projectId", targetId)
                .put("moduleId", moduleId)
                .put("revisionId", revId)
                .put("parents", parents)
                .put("baseRevisionId", parentHead?.takeIf { it.isNotEmpty() } ?: JSONObject.NULL)
                .put("stateObject", stateObjRef)
                .put("assets", assetsArr)
                .put("manifestDriveFileId", manifestDriveFileId)
                .put("lastWriterWins", true)
                .put("editedAtMs", editedAtMs),
            idempotencyKey = opId,
        )
        if (code !in 200..299 || res == null) error("Falha ao gravar a versão de $title (HTTP $code).")
        if (res.optBoolean("superseded", false)) return null
        val finalHead = res.optString("head").ifBlank { revId }
        cat.getJSONObject("revisions").put(revId, manifest)

        var totalBytes = updatedStateBytes.size.toLong()
        val materializedAssets = mutableListOf<Pair<String, File>>()
        val blobFilesBySha = mutableMapOf<String, File>()
        for (a in 0 until assetsArr.length()) {
            val ao = assetsArr.getJSONObject(a)
            val aSha = ao.optString("sha256")
            if (aSha.isEmpty()) continue
            totalBytes += ao.optLong("bytes", 0L)
            val bf = getBlobFile(aSha) ?: continue
            materializedAssets.add(ao.optString("originalName").ifBlank { "${aSha.take(12)}.bin" } to bf)
            blobFilesBySha[aSha] = bf
        }
        val projs = cat.getJSONArray("projects")
        var entry: JSONObject? = null
        for (i in 0 until projs.length()) if (projs.getJSONObject(i).optString("projectId") == targetId) entry = projs.getJSONObject(i)
        (entry ?: JSONObject().also { projs.put(it) })
            .put("projectId", targetId)
            .put("moduleId", moduleId)
            .put("title", title)
            .put("lifecycle", "ACTIVE")
            .put("syncState", "synced")
            .put("headRevisionId", finalHead)
            .put("updatedAt", Instant.now().toString())
            .put("estimatedBytes", totalBytes)
        saveCatalog(cat)
        val onDevice = entry?.optBoolean("deviceRemoved", false) != true
        if (onDevice && materializedAssets.size == assetsArr.length()) {
            materializeProjectLocal(targetId, moduleId, updatedStateBytes, materializedAssets, blobFilesBySha)
            recordMaterialized(targetId, moduleId, finalHead)
        }
        return finalHead
    }

    /** Chave do conteúdo sem id/título: estado normalizado + mídias. Igual para cópias idênticas. */
    private fun contentKeyOf(moduleId: String, manifest: JSONObject): String? {
        val stateSha = manifest.optJSONObject("stateObject")?.optString("sha256").orEmpty()
        if (stateSha.isEmpty()) return null
        val stateBytes = getBlob(stateSha) ?: return null
        val normalized = applyTitleToStateJson(moduleId, stateBytes, "__slt_norm__", "__slt_norm__")
        val assets = mutableSetOf<String>()
        manifest.optJSONArray("assets")?.let { arr ->
            for (i in 0 until arr.length()) arr.getJSONObject(i).optString("sha256").takeIf { it.isNotEmpty() }?.let { assets.add(it) }
        }
        return CanonicalJson.sha256Hex("${CanonicalJson.sha256Hex(normalized)}|${assets.sorted().joinToString(",")}")
    }

    /**
     * Junta ao projeto original as cópias `-android`, `-desktop`, `-web` criadas pelas versões anteriores
     * ([CloudSyncDuplicates.planForkMerge]): a alteração mais recente do grupo vira a versão do original e as
     * cópias vão para a Lixeira (90 dias, recuperável), liberando a pasta local delas.
     */
    private fun consolidateDuplicateCopies(sess: AndroidCloudSession, ns: String, gen: Int): Int {
        val cat = loadCatalog()
        val projs = cat.getJSONArray("projects")
        val revs = cat.getJSONObject("revisions")
        val items = mutableListOf<CloudSyncDuplicates.ForkMergeItem>()
        val byId = mutableMapOf<String, JSONObject>()
        for (i in 0 until projs.length()) {
            val p = projs.getJSONObject(i)
            if (p.optString("lifecycle", "ACTIVE") != "ACTIVE" || p.optString("syncState") != "synced") continue
            val manifest = revs.optJSONObject(p.optString("headRevisionId")) ?: continue
            val mod = p.getString("moduleId")
            val pid = p.getString("projectId")
            byId[pid] = p
            items.add(CloudSyncDuplicates.ForkMergeItem(pid, mod, p.optString("title"), editedAtOf(manifest), contentKeyOf(mod, manifest)))
        }
        val plan = CloudSyncDuplicates.planForkMerge(items)
        if (plan.trash.isEmpty() && plan.promote.isEmpty()) return 0
        val keepFromTrash = mutableSetOf<String>()
        for (pr in plan.promote) {
            checkCancelled()
            val from = byId[pr.fromProjectId] ?: continue
            val into = byId[pr.intoProjectId] ?: continue
            val manifest = revs.optJSONObject(from.optString("headRevisionId"))
            val stateBytes = manifest?.optJSONObject("stateObject")?.optString("sha256")?.let { getBlob(it) }
            val ok = manifest != null && stateBytes != null && runCatching {
                commitContentAsHead(
                    sess, cat, ns, gen, into.getString("moduleId"), pr.intoProjectId, pr.title, stateBytes,
                    manifest.optJSONArray("assets") ?: JSONArray(), into.optString("headRevisionId"), editedAtOf(manifest),
                )
                true
            }.getOrElse { if (it is CancellationException) throw it else false }
            // Sem conseguir levar a alteração mais nova para o original, a cópia fica (nada se perde).
            if (!ok) keepFromTrash.add(pr.fromProjectId)
        }
        var cleaned = 0
        for (pid in plan.trash) {
            if (pid in keepFromTrash) continue
            checkCancelled()
            val opId = UUID.randomUUID().toString()
            val (code, res) = runCatching {
                postJson(
                    sess,
                    "/api/cloud-sync/v1/commits",
                    JSONObject().put("kind", "trash").put("opId", opId).put("generation", gen).put("projectId", pid),
                    idempotencyKey = opId,
                )
            }.getOrElse { if (it is CancellationException) throw it else 0 to null }
            if (code !in 200..299) continue
            for (i in 0 until projs.length()) {
                val p = projs.getJSONObject(i)
                if (p.getString("projectId") != pid) continue
                p.put("lifecycle", "TRASHED")
                p.put("syncState", "trashed")
                val mod = p.getString("moduleId")
                addLocalTrashEntry(
                    cat, pid, mod, p.optString("title", pid), p.optString("headRevisionId"),
                    res?.optLong("deletedAtMs", System.currentTimeMillis()) ?: System.currentTimeMillis(),
                    res?.optLong("purgeAfterMs", 0L) ?: 0L,
                    p.optLong("estimatedBytes", 0L),
                )
                // O conteúdo continua no Drive (e na Lixeira); só a cópia materializada sai do aparelho.
                materializedDirFor(pid, mod)?.takeIf { it.isDirectory }?.deleteRecursively()
                forgetDisk(pid)
            }
            cleaned++
            saveCatalog(cat)
        }
        return cleaned
    }

    private var lastSettingWallMs = 0L
    private var lastSettingCounter = 0

    private fun settingCompositeKey(scope: String, moduleId: String?, projectId: String?, key: String): String =
        "$scope:${moduleId.orEmpty()}:${projectId.orEmpty()}:$key"

    /**
     * Grava uma configuração sincronizável com relógio HLC no catálogo existente (`settings`) e
     * enfileira para o mesmo endpoint `/api/cloud-sync/v1/commits` (`kind: "settings"`), sem backend paralelo.
     */
    @Synchronized
    fun setSyncableSetting(
        key: String,
        value: Any?,
        scope: String = "global",
        moduleId: String? = null,
        projectId: String? = null,
        tombstone: Boolean = false,
    ): JSONObject {
        require(CloudSyncConstants.isSettingSyncable(key)) { "Chave estritamente local não pode ser sincronizada: $key" }
        require(scope in setOf("global", "module", "project")) { "Escopo inválido: $scope" }

        val nowMs = System.currentTimeMillis()
        if (nowMs > lastSettingWallMs) {
            lastSettingWallMs = nowMs
            lastSettingCounter = 0
        } else {
            lastSettingCounter++
        }
        val record = JSONObject()
            .put("key", key)
            .put("scope", scope)
            .put("moduleId", moduleId ?: JSONObject.NULL)
            .put("projectId", projectId ?: JSONObject.NULL)
            .put("value", if (tombstone || value == null) JSONObject.NULL else value)
            .put("schemaVersion", 1)
            .put(
                "hlc",
                JSONObject()
                    .put("wallMs", lastSettingWallMs)
                    .put("counter", lastSettingCounter)
                    .put("deviceId", currentSession?.deviceId ?: "android-device"),
            )
            .put("tombstone", tombstone)

        val cat = loadCatalog()
        upsertSettingInCatalog(cat, record)
        if (currentSession != null) {
            val pending = cat.optJSONArray("pendingSettings") ?: JSONArray().also { cat.put("pendingSettings", it) }
            pending.put(JSONObject().put("opId", UUID.randomUUID().toString()).put("record", record))
        }
        saveCatalog(cat)
        return record
    }

    @Synchronized
    fun getSyncableSetting(
        key: String,
        scope: String = "global",
        moduleId: String? = null,
        projectId: String? = null,
    ): JSONObject? {
        val alvo = settingCompositeKey(scope, moduleId, projectId, key)
        val settings = loadCatalog().optJSONArray("settings") ?: return null
        var melhor: JSONObject? = null
        var melhorWall = -1L
        for (i in 0 until settings.length()) {
            val item = settings.optJSONObject(i) ?: continue
            val ck = settingCompositeKey(
                item.optString("scope", "global"),
                item.optString("moduleId").takeIf { !item.isNull("moduleId") && it.isNotEmpty() },
                item.optString("projectId").takeIf { !item.isNull("projectId") && it.isNotEmpty() },
                item.optString("key"),
            )
            if (ck != alvo) continue
            val wall = item.optJSONObject("hlc")?.optLong("wallMs", 0L) ?: 0L
            if (wall >= melhorWall) {
                melhorWall = wall
                melhor = item
            }
        }
        return melhor
    }

    /**
     * Backup opt-in de preferências, playlists e sessão do SLT Player, sem mídia, bytes, modelos,
     * caminhos ou URIs. Ao desativar com [limparAoDesativar], grava tombstones nas três chaves.
     */
    internal fun sincronizarBackupDoPlayer(
        estado: br.com.smellsliketech.converter.player.EstadoDoPlayerLocal,
        limparAoDesativar: Boolean = false,
    ): Pair<Boolean, Boolean> {
        val limpo = br.com.smellsliketech.converter.player.ArmazenamentoDeSessaoDoPlayer.sanitizar(estado)
        val mod = br.com.smellsliketech.converter.player.ArmazenamentoDeSessaoDoPlayer.MODULO_CLOUD
        if (!limpo.cloudBackupEnabled) {
            if (!limparAoDesativar) return false to false
            setSyncableSetting(br.com.smellsliketech.converter.player.ArmazenamentoDeSessaoDoPlayer.CHAVE_PREFERENCIAS, null, "module", mod, tombstone = true)
            setSyncableSetting(br.com.smellsliketech.converter.player.ArmazenamentoDeSessaoDoPlayer.CHAVE_PLAYLISTS, null, "module", mod, tombstone = true)
            setSyncableSetting(br.com.smellsliketech.converter.player.ArmazenamentoDeSessaoDoPlayer.CHAVE_SESSAO, null, "module", mod, tombstone = true)
            return false to true
        }
        val (prefs, playlists, sessao) = br.com.smellsliketech.converter.player.ArmazenamentoDeSessaoDoPlayer.construirPayloadNuvem(limpo)
        setSyncableSetting(br.com.smellsliketech.converter.player.ArmazenamentoDeSessaoDoPlayer.CHAVE_PREFERENCIAS, prefs, "module", mod)
        setSyncableSetting(br.com.smellsliketech.converter.player.ArmazenamentoDeSessaoDoPlayer.CHAVE_PLAYLISTS, playlists, "module", mod)
        setSyncableSetting(br.com.smellsliketech.converter.player.ArmazenamentoDeSessaoDoPlayer.CHAVE_SESSAO, sessao, "module", mod)
        return true to false
    }

    internal fun restaurarBackupDoPlayer(
        atual: br.com.smellsliketech.converter.player.EstadoDoPlayerLocal,
    ): Pair<br.com.smellsliketech.converter.player.EstadoDoPlayerLocal, Boolean> {
        val mod = br.com.smellsliketech.converter.player.ArmazenamentoDeSessaoDoPlayer.MODULO_CLOUD
        val prefRec = getSyncableSetting(br.com.smellsliketech.converter.player.ArmazenamentoDeSessaoDoPlayer.CHAVE_PREFERENCIAS, "module", mod)
        val listRec = getSyncableSetting(br.com.smellsliketech.converter.player.ArmazenamentoDeSessaoDoPlayer.CHAVE_PLAYLISTS, "module", mod)
        val sessRec = getSyncableSetting(br.com.smellsliketech.converter.player.ArmazenamentoDeSessaoDoPlayer.CHAVE_SESSAO, "module", mod)
        val prefObj = if (prefRec != null && !prefRec.optBoolean("tombstone", false)) prefRec.optJSONObject("value") else null
        val listArr = if (listRec != null && !listRec.optBoolean("tombstone", false)) listRec.optJSONArray("value") else null
        val sessObj = if (sessRec != null && !sessRec.optBoolean("tombstone", false)) sessRec.optJSONObject("value") else null
        if (prefObj == null && listArr == null && sessObj == null) {
            return br.com.smellsliketech.converter.player.ArmazenamentoDeSessaoDoPlayer.sanitizar(atual) to false
        }
        return br.com.smellsliketech.converter.player.ArmazenamentoDeSessaoDoPlayer.aplicarPayloadNuvem(atual, prefObj, listArr, sessObj) to true
    }

    private fun upsertSettingInCatalog(cat: JSONObject, record: JSONObject) {
        val settings = cat.optJSONArray("settings") ?: JSONArray().also { cat.put("settings", it) }
        val alvo = settingCompositeKey(
            record.optString("scope", "global"),
            record.optString("moduleId").takeIf { !record.isNull("moduleId") && it.isNotEmpty() },
            record.optString("projectId").takeIf { !record.isNull("projectId") && it.isNotEmpty() },
            record.optString("key"),
        )
        val incomingWall = record.optJSONObject("hlc")?.optLong("wallMs", 0L) ?: 0L
        val next = JSONArray()
        var substituir = true
        for (i in 0 until settings.length()) {
            val item = settings.optJSONObject(i) ?: continue
            val ck = settingCompositeKey(
                item.optString("scope", "global"),
                item.optString("moduleId").takeIf { !item.isNull("moduleId") && it.isNotEmpty() },
                item.optString("projectId").takeIf { !item.isNull("projectId") && it.isNotEmpty() },
                item.optString("key"),
            )
            if (ck == alvo) {
                val existingWall = item.optJSONObject("hlc")?.optLong("wallMs", 0L) ?: 0L
                if (existingWall > incomingWall) {
                    next.put(item)
                    substituir = false
                }
            } else {
                next.put(item)
            }
        }
        if (substituir) next.put(record)
        cat.put("settings", next)
    }

    private fun enviarSettingsPendentes(sess: AndroidCloudSession, gen: Int) {
        val cat = loadCatalog()
        val pendentes = cat.optJSONArray("pendingSettings") ?: return
        if (pendentes.length() == 0) return
        val restantes = JSONArray()
        for (i in 0 until pendentes.length()) {
            val item = pendentes.optJSONObject(i) ?: continue
            val opId = item.optString("opId").ifEmpty { UUID.randomUUID().toString() }
            val rec = item.optJSONObject("record") ?: continue
            val body = JSONObject()
                .put("kind", "settings")
                .put("opId", opId)
                .put("generation", gen)
                .put("records", JSONArray().put(rec))
            val (code, _) = runCatching {
                postJson(sess, "/api/cloud-sync/v1/commits", body, idempotencyKey = opId)
            }.getOrElse { if (it is CancellationException) throw it else 0 to null }
            if (code !in 200..299) restantes.put(item)
        }
        cat.put("pendingSettings", restantes)
        saveCatalog(cat)
    }

    private fun aplicarSettingsRemotos(remoteSettings: JSONArray?) {
        if (remoteSettings == null || remoteSettings.length() == 0) return
        val cat = loadCatalog()
        var mudou = false
        for (i in 0 until remoteSettings.length()) {
            val rec = remoteSettings.optJSONObject(i) ?: continue
            if (!CloudSyncConstants.isSettingSyncable(rec.optString("key"))) continue
            upsertSettingInCatalog(cat, rec)
            mudou = true
        }
        if (mudou) saveCatalog(cat)
    }
}
