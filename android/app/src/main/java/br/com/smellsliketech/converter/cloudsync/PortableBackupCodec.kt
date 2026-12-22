package br.com.smellsliketech.converter.cloudsync

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class PortableBackupException(val code: String, message: String) : Exception(message)

data class BackupVerificationReport(
    val backupId: String,
    val kind: String,
    val createdAt: String,
    val encrypted: Boolean,
    val projectsCount: Int,
    val revisionsCount: Int,
    val assetsCount: Int,
    val settingsCount: Int,
    val trashCount: Int,
    val manifestSha256: String,
    val baseBackupId: String?,
    val baseManifestHash: String?,
)

data class VerifiedPortableBackup(
    val header: JSONObject,
    val manifest: JSONObject,
    val manifestSha256: String,
    val objects: Map<String, ByteArray>,
    val report: BackupVerificationReport,
)

/**
 * Codec portátil `.sltbackup` / `.sltproject` v1 para Android (Kotlin/JVM).
 * 100% interoperável bit-a-bit com Web (TypeScript/WebCrypto) e Windows (.NET 10).
 */
object PortableBackupCodec {
    const val FORMAT_VERSION = 1
    const val MAGIC = "SLTBACKUP"
    const val DEFAULT_ITERATIONS = 600_000
    const val MIN_ITERATIONS = 100_000
    const val MAX_ITERATIONS = 2_000_000
    const val DEFAULT_SEGMENT_SIZE = 1024 * 1024

    private val ENCRYPTED_MAGIC = byteArrayOf(0x53, 0x4C, 0x54, 0x45) // "SLTE"
    private val RESERVED_WIN = Regex("^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\.|$)", RegexOption.IGNORE_CASE)
    private val OBJECT_PATH = Regex("^objects/[0-9a-f]{64}(\\.enc)?$")
    private val rng = SecureRandom()

    fun validateEntryPath(path: String) {
        if (path.isEmpty() || path.length > 255 ||
            path.startsWith("/") || path.startsWith("\\") || path.contains("\\") || path.contains('\u0000') ||
            (path.length >= 2 && path[0].isLetter() && path[1] == ':')
        ) {
            throw PortableBackupException("BACKUP_INVALID", "Caminho proibido no backup: $path")
        }
        val parts = path.split("/")
        if (parts.size > 2) throw PortableBackupException("BACKUP_INVALID", "Profundidade excedida: $path")
        for (p in parts) {
            if (p.isEmpty() || p == "." || p == ".." || RESERVED_WIN.matches(p)) {
                throw PortableBackupException("BACKUP_INVALID", "Segmento proibido: $path")
            }
        }
        val allowed = path == "header.json" || path == "manifest.json" || path == "manifest.json.enc" ||
            path == "checksums.json" || OBJECT_PATH.matches(path)
        if (!allowed) throw PortableBackupException("BACKUP_INVALID", "Entrada fora da allowlist: $path")
    }

    private fun deriveKey(password: String?, salt: ByteArray, iterations: Int): SecretKeySpec {
        if (password.isNullOrEmpty()) {
            throw PortableBackupException("BACKUP_WRONG_PASSWORD", "Senha obrigatória para backup criptografado.")
        }
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) {
            throw PortableBackupException("BACKUP_INVALID", "Iterações PBKDF2 fora do intervalo: $iterations")
        }
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return SecretKeySpec(raw, "AES")
    }

    fun encryptSegmented(plain: ByteArray, key: SecretKeySpec, backupId: String, logicalPath: String, segmentSize: Int = DEFAULT_SEGMENT_SIZE): ByteArray {
        val totalSegments = maxOf(1, (plain.size + segmentSize - 1) / segmentSize)
        val out = ByteArrayOutputStream(plain.size + totalSegments * 36 + 12)
        val hdr = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN)
        hdr.put(ENCRYPTED_MAGIC)
        hdr.put(1.toByte())
        hdr.put(0.toByte()).put(0.toByte()).put(0.toByte())
        hdr.putInt(totalSegments)
        out.write(hdr.array())

        for (i in 0 until totalSegments) {
            val start = i * segmentSize
            val end = minOf(plain.size, start + segmentSize)
            val slice = plain.copyOfRange(start, end)
            val nonce = ByteArray(12).also { rng.nextBytes(it) }
            val aad = "SLTBACKUP:v1:$backupId:$logicalPath:$i:$totalSegments".toByteArray(Charsets.UTF_8)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
            cipher.updateAAD(aad)
            val ct = cipher.doFinal(slice)

            val segHdr = ByteBuffer.allocate(20).order(ByteOrder.BIG_ENDIAN)
            segHdr.putInt(i)
            segHdr.put(nonce)
            segHdr.putInt(ct.size)
            out.write(segHdr.array())
            out.write(ct)
        }
        return out.toByteArray()
    }

    fun decryptSegmented(encrypted: ByteArray, key: SecretKeySpec, backupId: String, logicalPath: String): ByteArray {
        if (encrypted.size < 12 || !encrypted.copyOfRange(0, 4).contentEquals(ENCRYPTED_MAGIC) || encrypted[4].toInt() != 1) {
            throw PortableBackupException("BACKUP_INVALID", "Cabeçalho SLTE inválido ou truncado.")
        }
        val bb = ByteBuffer.wrap(encrypted).order(ByteOrder.BIG_ENDIAN)
        val totalSegments = bb.getInt(8)
        if (totalSegments < 1 || totalSegments > 1_000_000) {
            throw PortableBackupException("BACKUP_INVALID", "Contagem de segmentos inválida.")
        }

        val out = ByteArrayOutputStream()
        var offset = 12
        for (i in 0 until totalSegments) {
            if (offset + 20 > encrypted.size) throw PortableBackupException("BACKUP_INVALID", "Segmento truncado.")
            val segIdx = bb.getInt(offset)
            if (segIdx != i) throw PortableBackupException("BACKUP_INVALID", "Ordem de segmento adulterada.")
            val nonce = encrypted.copyOfRange(offset + 4, offset + 16)
            val ctLen = bb.getInt(offset + 16)
            offset += 20
            if (ctLen < 16 || offset + ctLen > encrypted.size) throw PortableBackupException("BACKUP_INVALID", "Corpo de segmento truncado.")
            val ct = encrypted.copyOfRange(offset, offset + ctLen)
            offset += ctLen

            val aad = "SLTBACKUP:v1:$backupId:$logicalPath:$i:$totalSegments".toByteArray(Charsets.UTF_8)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce))
            cipher.updateAAD(aad)
            val plain = try {
                cipher.doFinal(ct)
            } catch (_: AEADBadTagException) {
                throw PortableBackupException("BACKUP_WRONG_PASSWORD", "Senha incorreta ou dados adulterados.")
            } catch (_: Exception) {
                throw PortableBackupException("BACKUP_WRONG_PASSWORD", "Falha ao descriptografar segmento.")
            }
            out.write(plain)
        }
        if (offset != encrypted.size) throw PortableBackupException("BACKUP_INVALID", "Bytes excedentes após o último segmento.")
        return out.toByteArray()
    }

    fun create(
        kind: String = "full",
        projects: JSONArray = JSONArray(),
        revisions: JSONArray = JSONArray(),
        objects: Map<String, ByteArray> = emptyMap(),
        settings: JSONArray = JSONArray(),
        trash: JSONArray = JSONArray(),
        tombstones: JSONArray = JSONArray(),
        password: String? = null,
        pbkdf2Iterations: Int = DEFAULT_ITERATIONS,
        segmentSize: Int = DEFAULT_SEGMENT_SIZE,
    ): Triple<ByteArray, String, String> {
        val backupId = UUID.randomUUID().toString()
        val createdAt = Instant.now().toString()
        val encrypted = !password.isNullOrEmpty()
        var key: SecretKeySpec? = null
        var encMeta: Any = JSONObject.NULL

        if (encrypted) {
            val salt = ByteArray(16).also { rng.nextBytes(it) }
            key = deriveKey(password, salt, pbkdf2Iterations)
            encMeta = JSONObject()
                .put("cipher", "AES-256-GCM")
                .put("iterations", pbkdf2Iterations)
                .put("kdf", "PBKDF2-HMAC-SHA256")
                .put("saltBase64", Base64.getEncoder().encodeToString(salt))
                .put("segmentSizeBytes", segmentSize)
        }

        val assetsObj = JSONObject()
        val sortedObjects = sortedMapOf<String, ByteArray>()
        for ((declared, data) in objects) {
            val actual = CanonicalJson.sha256Hex(data)
            if (declared != actual) throw PortableBackupException("SYNC_INTEGRITY_MISMATCH", "Hash divergente para $declared.")
            sortedObjects[actual] = data
            assetsObj.put(actual, JSONObject().put("bytes", data.size).put("sha256", actual))
        }

        val safeSettings = JSONArray()
        for (i in 0 until settings.length()) {
            val item = settings.getJSONObject(i)
            if (CloudSyncConstants.isSettingSyncable(item.optString("key"))) safeSettings.put(item)
        }

        val manifest = JSONObject()
            .put("schemaVersion", FORMAT_VERSION)
            .put("backupId", backupId)
            .put("createdAt", createdAt)
            .put("kind", kind)
            .put("baseBackupId", JSONObject.NULL)
            .put("baseManifestHash", JSONObject.NULL)
            .put("projects", projects)
            .put("revisions", revisions)
            .put("assets", assetsObj)
            .put("settings", safeSettings)
            .put("trash", trash)
            .put("tombstones", tombstones)
            .put("removedProjectIds", JSONArray())
            .put("removedSettingKeys", JSONArray())

        val manifestBytes = CanonicalJson.serialize(manifest).toByteArray(Charsets.UTF_8)
        val manifestSha = CanonicalJson.sha256Hex(manifestBytes)

        val mods = sortedSetOf<String>()
        val pIds = sortedSetOf<String>()
        for (i in 0 until projects.length()) {
            val po = projects.getJSONObject(i)
            po.optString("moduleId").takeIf { it.isNotEmpty() }?.let { mods.add(it) }
            po.optString("projectId").takeIf { it.isNotEmpty() }?.let { pIds.add(it) }
        }

        val header = JSONObject()
            .put("magic", MAGIC)
            .put("formatVersion", FORMAT_VERSION)
            .put("backupId", backupId)
            .put("createdAt", createdAt)
            .put("kind", kind)
            .put(
                "scope",
                JSONObject()
                    .put("includeSettings", safeSettings.length() > 0 || kind == "full" || kind == "settings")
                    .put("includeTrash", trash.length() > 0)
                    .put("includeVersions", revisions.length() > projects.length())
                    .put("modules", JSONArray(mods.toList()))
                    .put("projectIds", JSONArray(pIds.toList())),
            )
            .put(
                "counts",
                JSONObject()
                    .put("projects", projects.length())
                    .put("revisions", revisions.length())
                    .put("assets", sortedObjects.size)
                    .put("settings", safeSettings.length())
                    .put("trashItems", trash.length()),
            )
            .put("hashAlgorithm", "sha256")
            .put("compression", "store")
            .put("encrypted", encrypted)
            .put("encryption", encMeta)
            .put("baseBackupId", JSONObject.NULL)
            .put("baseManifestHash", JSONObject.NULL)

        val headerBytes = CanonicalJson.serialize(header).toByteArray(Charsets.UTF_8)
        val csList = mutableListOf<Triple<String, String, Int>>()
        val zipOutBuf = ByteArrayOutputStream()

        ZipOutputStream(zipOutBuf).use { zos ->
            fun add(path: String, data: ByteArray, compress: Boolean) {
                validateEntryPath(path)
                zos.setLevel(if (compress) Deflater.DEFAULT_COMPRESSION else Deflater.NO_COMPRESSION)
                zos.putNextEntry(ZipEntry(path))
                zos.write(data)
                zos.closeEntry()
                csList.add(Triple(path, CanonicalJson.sha256Hex(data), data.size))
            }

            add("header.json", headerBytes, true)
            if (encrypted) {
                add("manifest.json.enc", encryptSegmented(manifestBytes, key!!, backupId, "manifest.json", segmentSize), false)
                for ((h, data) in sortedObjects) {
                    add("objects/$h.enc", encryptSegmented(data, key, backupId, "objects/$h", segmentSize), false)
                }
            } else {
                add("manifest.json", manifestBytes, true)
                for ((h, data) in sortedObjects) {
                    add("objects/$h", data, false)
                }
            }

            csList.sortBy { it.first }
            val entriesArr = JSONArray()
            for ((p, sha, len) in csList) {
                entriesArr.put(JSONObject().put("bytes", len).put("path", p).put("sha256", sha))
            }
            val csObj = JSONObject()
                .put("schemaVersion", FORMAT_VERSION)
                .put("backupId", backupId)
                .put("manifestSha256", manifestSha)
                .put("entries", entriesArr)

            if (encrypted) {
                val coreBytes = CanonicalJson.serialize(csObj).toByteArray(Charsets.UTF_8)
                val nonce = ByteArray(12).also { rng.nextBytes(it) }
                val aad = "SLTBACKUP:v1:$backupId:checksums.json:0:1".toByteArray(Charsets.UTF_8)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key!!, GCMParameterSpec(128, nonce))
                cipher.updateAAD(aad)
                val ct = cipher.doFinal(coreBytes)
                csObj.put(
                    "encryptedAuth",
                    JSONObject()
                        .put("nonceBase64", Base64.getEncoder().encodeToString(nonce))
                        .put("ciphertextBase64", Base64.getEncoder().encodeToString(ct)),
                )
            }

            zos.setLevel(Deflater.DEFAULT_COMPRESSION)
            zos.putNextEntry(ZipEntry("checksums.json"))
            zos.write(CanonicalJson.serialize(csObj).toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val archive = zipOutBuf.toByteArray()
        return Triple(archive, CanonicalJson.sha256Hex(archive), manifestSha)
    }

    fun readAndVerify(archiveBytes: ByteArray, password: String? = null, maxEntries: Int = 50_000): VerifiedPortableBackup {
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(archiveBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entries.size >= maxEntries) throw PortableBackupException("BACKUP_INVALID", "Limite de entradas excedido.")
                validateEntryPath(entry.name)
                if (entries.containsKey(entry.name)) throw PortableBackupException("BACKUP_INVALID", "Entrada duplicada: ${entry.name}")
                entries[entry.name] = zis.readBytes()
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val headerRaw = entries["header.json"] ?: throw PortableBackupException("BACKUP_INVALID", "header.json ausente.")
        val csRaw = entries["checksums.json"] ?: throw PortableBackupException("BACKUP_INVALID", "checksums.json ausente.")
        val header = JSONObject(String(headerRaw, Charsets.UTF_8))
        val checksums = JSONObject(String(csRaw, Charsets.UTF_8))
        if (header.optString("magic") != MAGIC || header.optInt("formatVersion") != FORMAT_VERSION) {
            throw PortableBackupException("BACKUP_INVALID", "Cabeçalho ou versão não suportada.")
        }
        val backupId = header.getString("backupId")
        if (checksums.optString("backupId") != backupId) throw PortableBackupException("BACKUP_INVALID", "backupId divergente.")

        val encrypted = header.optBoolean("encrypted", false)
        var key: SecretKeySpec? = null
        if (encrypted) {
            val enc = header.getJSONObject("encryption")
            val salt = Base64.getDecoder().decode(enc.getString("saltBase64"))
            val iterations = enc.getInt("iterations")
            key = deriveKey(password, salt, iterations)

            val auth = checksums.optJSONObject("encryptedAuth") ?: throw PortableBackupException("BACKUP_INVALID", "encryptedAuth ausente.")
            val nonce = Base64.getDecoder().decode(auth.getString("nonceBase64"))
            val ct = Base64.getDecoder().decode(auth.getString("ciphertextBase64"))
            val aad = "SLTBACKUP:v1:$backupId:checksums.json:0:1".toByteArray(Charsets.UTF_8)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce))
            cipher.updateAAD(aad)
            val plain = try {
                cipher.doFinal(ct)
            } catch (_: Exception) {
                throw PortableBackupException("BACKUP_WRONG_PASSWORD", "Senha incorreta ou checksums.json adulterado.")
            }
            val expectedCore = JSONObject()
                .put("schemaVersion", checksums.getInt("schemaVersion"))
                .put("backupId", backupId)
                .put("manifestSha256", checksums.getString("manifestSha256"))
                .put("entries", checksums.getJSONArray("entries"))
            if (String(plain, Charsets.UTF_8) != CanonicalJson.serialize(expectedCore)) {
                throw PortableBackupException("SYNC_INTEGRITY_MISMATCH", "checksums.json adulterado.")
            }
        }

        val csArr = checksums.getJSONArray("entries")
        if (csArr.length() != entries.size - 1) throw PortableBackupException("SYNC_INTEGRITY_MISMATCH", "Contagem de entradas divergente.")
        for (i in 0 until csArr.length()) {
            val e = csArr.getJSONObject(i)
            val p = e.getString("path")
            val bytes = entries[p] ?: throw PortableBackupException("SYNC_INTEGRITY_MISMATCH", "Entrada ausente: $p")
            if (bytes.size != e.getInt("bytes") || CanonicalJson.sha256Hex(bytes) != e.getString("sha256")) {
                throw PortableBackupException("SYNC_INTEGRITY_MISMATCH", "Corrupção detectada em $p.")
            }
        }

        val manifestPath = if (encrypted) "manifest.json.enc" else "manifest.json"
        val rawManifest = entries[manifestPath] ?: throw PortableBackupException("BACKUP_INVALID", "$manifestPath ausente.")
        val plainManifest = if (encrypted) decryptSegmented(rawManifest, key!!, backupId, "manifest.json") else rawManifest
        val actualManifestSha = CanonicalJson.sha256Hex(plainManifest)
        if (actualManifestSha != checksums.getString("manifestSha256")) {
            throw PortableBackupException("SYNC_INTEGRITY_MISMATCH", "Hash do manifesto divergente.")
        }

        val manifest = JSONObject(String(plainManifest, Charsets.UTF_8))
        val assetsObj = manifest.optJSONObject("assets") ?: JSONObject()
        val objects = linkedMapOf<String, ByteArray>()
        val it = assetsObj.keys()
        while (it.hasNext()) {
            val hash = it.next()
            val meta = assetsObj.getJSONObject(hash)
            val objPath = if (encrypted) "objects/$hash.enc" else "objects/$hash"
            val rawObj = entries[objPath] ?: throw PortableBackupException("SYNC_BLOB_MISSING", "Objeto ausente: $hash")
            val plainObj = if (encrypted) decryptSegmented(rawObj, key!!, backupId, "objects/$hash") else rawObj
            if (plainObj.size != meta.getInt("bytes") || CanonicalJson.sha256Hex(plainObj) != hash) {
                throw PortableBackupException("SYNC_INTEGRITY_MISMATCH", "Hash inválido para objeto $hash.")
            }
            objects[hash] = plainObj
        }

        val report = BackupVerificationReport(
            backupId = backupId,
            kind = header.getString("kind"),
            createdAt = header.getString("createdAt"),
            encrypted = encrypted,
            projectsCount = manifest.optJSONArray("projects")?.length() ?: 0,
            revisionsCount = manifest.optJSONArray("revisions")?.length() ?: 0,
            assetsCount = objects.size,
            settingsCount = manifest.optJSONArray("settings")?.length() ?: 0,
            trashCount = manifest.optJSONArray("trash")?.length() ?: 0,
            manifestSha256 = actualManifestSha,
            baseBackupId = header.optString("baseBackupId").takeIf { it.isNotEmpty() && !header.isNull("baseBackupId") },
            baseManifestHash = header.optString("baseManifestHash").takeIf { it.isNotEmpty() && !header.isNull("baseManifestHash") },
        )
        return VerifiedPortableBackup(header, manifest, actualManifestSha, objects, report)
    }
}
