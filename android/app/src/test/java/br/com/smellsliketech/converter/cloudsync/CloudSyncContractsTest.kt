package br.com.smellsliketech.converter.cloudsync

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

class CloudSyncContractsTest {

    private fun findGoldenFile(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val candidate = File(dir, "packages/cloud-sync-contracts/fixtures/golden-v1.json")
            if (candidate.exists()) return candidate
            dir = dir.parentFile
        }
        error("Não foi possível localizar golden-v1.json")
    }

    @Test
    fun canonicalJson_e_backupPortatil_interoperamBitABitComWebEWindows() {
        val golden = JSONObject(findGoldenFile().readText(Charsets.UTF_8))

        // 1. Canonicalização RFC 8785 e SHA-256
        val canonicalTest = golden.getJSONObject("canonicalTest")
        val actualJson = CanonicalJson.serialize(canonicalTest.get("input"))
        assertEquals(canonicalTest.getString("expectedJson"), actualJson)
        assertEquals(canonicalTest.getString("expectedSha256"), CanonicalJson.sha256Hex(actualJson))

        val manifestTest = golden.getJSONObject("manifestTest")
        val actualManifest = CanonicalJson.serialize(manifestTest.getJSONObject("manifest"))
        assertEquals(manifestTest.getString("expectedCanonicalJson"), actualManifest)
        assertEquals(manifestTest.getString("expectedSha256"), CanonicalJson.sha256Hex(actualManifest))

        // 2. Backup .sltbackup plain gerado pelo Node/Web abre e verifica no Android
        val plainBytes = Base64.getDecoder().decode(golden.getString("backupPlainBase64"))
        val plainRes = PortableBackupCodec.readAndVerify(plainBytes)
        assertEquals(golden.getString("backupPlainManifestSha256"), plainRes.manifestSha256)
        assertEquals(1, plainRes.report.projectsCount)
        assertEquals(2, plainRes.report.assetsCount)

        // 3. Backup .sltbackup criptografado (AES-256-GCM + PBKDF2-HMAC-SHA256) gerado pelo Node/Web abre no Android
        val encBytes = Base64.getDecoder().decode(golden.getString("backupEncryptedBase64"))
        val pwd = golden.getString("backupEncryptedPassword")
        val encRes = PortableBackupCodec.readAndVerify(encBytes, pwd)
        assertEquals(golden.getString("backupEncryptedManifestSha256"), encRes.manifestSha256)
        assertTrue(encRes.report.encrypted)

        // 4. Senha incorreta e adulteração de byte devem falhar
        var failedWrongPwd = false
        try {
            PortableBackupCodec.readAndVerify(encBytes, "senha-errada")
        } catch (e: PortableBackupException) {
            failedWrongPwd = e.code == "BACKUP_WRONG_PASSWORD"
        }
        assertTrue(failedWrongPwd)

        val tampered = encBytes.copyOf()
        tampered[tampered.size / 2] = (tampered[tampered.size / 2].toInt() xor 0x01).toByte()
        var failedTampered = false
        try {
            PortableBackupCodec.readAndVerify(tampered, pwd)
        } catch (_: Exception) {
            failedTampered = true
        }
        assertTrue(failedTampered)
    }

    @Test
    fun backupRoundTrip_lixeira90Dias_e_segurancaDeChavesEPaths() {
        assertTrue(CloudSyncConstants.isSettingSyncable("ui.language"))
        assertFalse(CloudSyncConstants.isSettingSyncable("license.key"))
        assertFalse(CloudSyncConstants.isSettingSyncable("auth.refreshToken"))
        assertFalse(CloudSyncConstants.isSettingSyncable("path.output"))

        val deletedAt = 1_767_225_600_000L
        val purgeAfter = CloudSyncConstants.computeTrashPurgeAfter(deletedAt)
        assertFalse(CloudSyncConstants.isTrashExpired(purgeAfter, purgeAfter - 1))
        assertTrue(CloudSyncConstants.isTrashExpired(purgeAfter, purgeAfter))

        // Cria backup criptografado no Android e verifica round-trip completo
        val assetBytes = "android-sticker-pack-bytes".toByteArray(Charsets.UTF_8)
        val assetSha = CanonicalJson.sha256Hex(assetBytes)
        val (archive, _, manifestSha) = PortableBackupCodec.create(
            kind = "project",
            projects = JSONArray().put(JSONObject().put("projectId", "11111111-1111-4111-8111-111111111111").put("moduleId", "stickers")),
            revisions = JSONArray(),
            objects = mapOf(assetSha to assetBytes),
            password = "android-backup-pass!",
            pbkdf2Iterations = 100_000,
        )
        val verified = PortableBackupCodec.readAndVerify(archive, "android-backup-pass!")
        assertEquals(manifestSha, verified.manifestSha256)
        assertTrue(verified.objects[assetSha]!!.contentEquals(assetBytes))

        // Caminhos hostis bloqueados
        for (bad in listOf("../evil.txt", "/etc/passwd", "objects/CON", "bin/app.exe")) {
            var rejected = false
            try {
                PortableBackupCodec.validateEntryPath(bad)
            } catch (_: PortableBackupException) {
                rejected = true
            }
            assertTrue("Deveria rejeitar $bad", rejected)
        }
    }

    @Test
    fun ingestaoERestauracaoCompletaDosQuatroModulos() {
        val origem = java.nio.file.Files.createTempDirectory("slt-and-src").toFile()
        val destino = java.nio.file.Files.createTempDirectory("slt-and-dst").toFile()
        try {
            // 1. Estúdio Musical
            val musicDir = File(origem, "musica/m1").apply { mkdirs() }
            File(musicDir, "midias").apply { mkdirs() }
            val wavBytes = "RIFF-mock-wav-data".toByteArray(Charsets.UTF_8)
            File(musicDir, "midias/voz.wav").writeBytes(wavBytes)
            File(musicDir, "projeto.json").writeText(JSONObject().put("id", "m1").put("titulo", "Wolf").toString())

            // 2. Pacote de Figurinhas Android (com bandeja, figurinha, projeto reeditável e som)
            val packDir = File(origem, "figurinhas/slt_pack1").apply { mkdirs() }
            val projStickerDir = File(packDir, "projetos/01").apply { mkdirs() }
            val webpBytes = "RIFFWEBP-mock".toByteArray(Charsets.UTF_8)
            val trayBytes = "PNG-tray-mock".toByteArray(Charsets.UTF_8)
            val somBytes = "M4A-sound-mock".toByteArray(Charsets.UTF_8)
            File(packDir, "bandeja.png").writeBytes(trayBytes)
            File(packDir, "01.webp").writeBytes(webpBytes)
            File(projStickerDir, "projeto.json").writeText(JSONObject().put("versao", 6).put("animada", false).toString())
            File(projStickerDir, "som-1.m4a").writeBytes(somBytes)
            File(packDir, "pacote.json").writeText(
                JSONObject()
                    .put("nome", "Rock Pack")
                    .put("autor", "SLT")
                    .put("animado", false)
                    .put("versao", 2)
                    .put("figurinhas", JSONArray().put(JSONObject().put("arquivo", "01.webp").put("emojis", JSONArray().put("🎸"))))
                    .toString(),
            )

            // 3. Estúdio de Vídeo (workspace atual com mídia)
            val videoDir = File(origem, "estudio/atual").apply { mkdirs() }
            val videoMidia = File(videoDir, "midias/clipe.mp4").apply { parentFile?.mkdirs(); writeBytes("MP4-clip-mock".toByteArray(Charsets.UTF_8)) }
            File(videoDir, "cloud_id").writeText("video-demo-1")
            File(videoDir, "projeto.json").writeText(
                JSONObject()
                    .put("versao", 5)
                    .put("destino", "reels")
                    .put("largura", 1080)
                    .put("altura", 1920)
                    .put("fps", 30)
                    .put("saida", "video")
                    .put("clipes", JSONArray().put(JSONObject().put("id", "c1").put("arquivo", videoMidia.absolutePath).put("tipo", "video")))
                    .put("textos", JSONArray())
                    .put("audios", JSONArray())
                    .put("camadas", JSONArray())
                    .toString(),
            )

            // 4. Estúdio de Imagem (manifest v2 + asset por SHA-256)
            val imgBytes = "PNG-photo-mock".toByteArray(Charsets.UTF_8)
            val imgSha = CanonicalJson.sha256Hex(imgBytes)
            val imgDocId = "img-doc-1"
            val imgDir = File(origem, "imagem/$imgDocId").apply { mkdirs() }
            File(imgDir, "assets/$imgSha").apply { parentFile?.mkdirs(); writeBytes(imgBytes) }
            File(imgDir, "manifest.json").writeText(
                JSONObject()
                    .put("schemaVersion", 2)
                    .put("documentId", imgDocId)
                    .put("title", "Capa do Album")
                    .put("canvas", JSONObject().put("width", 1080).put("height", 1080).put("colorSpace", "sRGB").put("pixelFormat", "RGBA8"))
                    .put("layers", JSONArray().put(JSONObject().put("id", "l1").put("tipo", "foto").put("nome", "Foto").put("asset", imgSha)))
                    .toString(),
            )

            val storeOrigem = AndroidCloudSyncStore(origem)
            assertEquals(4, storeOrigem.ingestAllLocalProjects())
            // Segunda passagem sem mudanças não duplica revisões
            assertEquals(0, storeOrigem.ingestAllLocalProjects())

            val mods = storeOrigem.listProjects().map { it.moduleId }.toSet()
            assertEquals(setOf("music-studio", "stickers", "video-studio", "image-editor"), mods)

            // Exporta backup .sltbackup e importa em outro celular limpo -> todos os 4 módulos materializam no disco
            val (backupBytes, _, count) = storeOrigem.exportPortableBackupBytes()
            assertEquals(4, count)

            val storeDestino = AndroidCloudSyncStore(destino)
            assertEquals(4, storeDestino.importPortableBackupBytes(backupBytes, copyOnConflict = false))

            assertTrue(File(destino, "musica/m1/projeto.json").isFile)
            assertTrue(File(destino, "musica/m1/midias/voz.wav").readBytes().contentEquals(wavBytes))

            assertTrue(File(destino, "figurinhas/slt_pack1/pacote.json").isFile)
            assertTrue(File(destino, "figurinhas/slt_pack1/01.webp").readBytes().contentEquals(webpBytes))
            assertTrue(File(destino, "figurinhas/slt_pack1/bandeja.png").readBytes().contentEquals(trayBytes))
            assertTrue(File(destino, "figurinhas/slt_pack1/projetos/01/projeto.json").isFile)
            assertTrue(File(destino, "figurinhas/slt_pack1/projetos/01/som-1.m4a").readBytes().contentEquals(somBytes))

            assertTrue(File(destino, "estudio/projetos/video-demo-1/projeto.json").isFile)
            assertTrue(File(destino, "estudio/projetos/video-demo-1/midias/000.mp4").readBytes().contentEquals("MP4-clip-mock".toByteArray(Charsets.UTF_8)))

            assertTrue(File(destino, "imagem/$imgDocId/manifest.json").isFile)
            assertTrue(File(destino, "imagem/$imgDocId/assets/$imgSha").readBytes().contentEquals(imgBytes))
        } finally {
            origem.deleteRecursively()
            destino.deleteRecursively()
        }
    }

    @Test
    fun sufixoDePlataformaResolveDivergenciaSemDuplicar() {
        assertEquals("Wolf-android", AndroidCloudSyncStore.buildPlatformSuffixTitle("Wolf", "android"))
        assertEquals("Wolf-desktop", AndroidCloudSyncStore.buildPlatformSuffixTitle("Wolf", "windows"))
        assertEquals("Wolf-web", AndroidCloudSyncStore.buildPlatformSuffixTitle("Wolf", "web"))
        assertEquals(
            "Wolf-android-2",
            AndroidCloudSyncStore.buildPlatformSuffixTitle("Wolf-android", "android", listOf("Wolf-android")),
        )
        assertEquals(
            "Drain You-android-3",
            AndroidCloudSyncStore.buildPlatformSuffixTitle("Drain You", "android", listOf("Drain You-android", "Drain You-android-2")),
        )

        val musicRenamed = JSONObject(
            String(
                AndroidCloudSyncStore.applyTitleToStateJson(
                    "music-studio",
                    JSONObject().put("id", "orig").put("titulo", "Wolf").toString().toByteArray(Charsets.UTF_8),
                    "fork-1",
                    "Wolf-android",
                ),
                Charsets.UTF_8,
            ),
        )
        assertEquals("fork-1", musicRenamed.getString("id"))
        assertEquals("Wolf-android", musicRenamed.getString("titulo"))
    }

    @Test
    fun sessaoComExclusaoPendentePausaAutoBackupEConservaDatas() {
        val ativa = AndroidCloudSession(
            sessionToken = "tok-123",
            accountId = "acc-1",
            deviceId = "dev-1",
            emailMasked = "m***@gmail.com",
            driveNamespace = CloudSyncConstants.DRIVE_NAMESPACE_PROD,
            generation = 1,
            maintenanceEnabled = true,
            grantStatus = "active",
        )
        assertFalse(ativa.deletionPending)
        assertEquals(null, ativa.deletionScheduledFor)

        val pendente = ativa.copy(
            deletionPending = true,
            deletionRequestedAt = 1_766_318_400_000L,
            deletionScheduledFor = 1_768_910_400_000L,
        )
        assertTrue(pendente.deletionPending)
        assertEquals(1_768_910_400_000L, pendente.deletionScheduledFor)
    }
}
