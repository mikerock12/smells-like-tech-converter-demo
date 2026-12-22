package br.com.smellsliketech.converter.cloudsync

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Cópia única por plataforma, limpeza das cópias repetidas e indexação sem retrabalho,
 * conferidas contra `packages/cloud-sync-contracts/fixtures/duplicates-v1.json` (o mesmo arquivo
 * usado pelos testes do Node e do Windows).
 */
class CloudSyncDuplicatesTest {

    private fun fixture(): JSONObject {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val f = File(dir, "packages/cloud-sync-contracts/fixtures/duplicates-v1.json")
            if (f.exists()) return JSONObject(f.readText(Charsets.UTF_8))
            dir = dir.parentFile
        }
        error("Não foi possível localizar duplicates-v1.json")
    }

    private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

    @Test
    fun separaTituloBaseEPlataforma() {
        val split = fixture().getJSONArray("split")
        for (i in 0 until split.length()) {
            val c = split.getJSONObject(i)
            val parts = CloudSyncDuplicates.splitPlatformSuffixTitle(c.getString("title"))
            assertEquals(c.getString("title"), c.getString("base"), parts.base)
            assertEquals(c.getString("title"), if (c.isNull("platform")) null else c.getString("platform"), parts.platform)
            assertEquals(c.getString("title"), c.getInt("index"), parts.index)
        }
    }

    @Test
    fun copiaPorPlataformaTemIdDeterministico() {
        val ids = fixture().getJSONArray("forkIds")
        for (i in 0 until ids.length()) {
            val c = ids.getJSONObject(i)
            assertEquals(c.getString("seed"), CloudSyncDuplicates.forkProjectSeed(c.getString("projectId"), c.getString("platform")))
            assertEquals(
                c.getString("forkProjectId"),
                CloudSyncDuplicates.forkProjectId(c.getString("projectId"), c.getString("moduleId"), c.getString("platform")),
            )
        }
        assertNotEquals(
            CloudSyncDuplicates.forkProjectId("p1", "music-studio", "android"),
            CloudSyncDuplicates.forkProjectId("p1", "music-studio", "desktop"),
        )
    }

    @Test
    fun pesquisaIgualAoNodeEAoWindows() {
        val cases = fixture().getJSONArray("search")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            assertEquals(c.getString("normalizedTitle"), CloudSyncDuplicates.normalizeSearchText(c.getString("title")))
            assertEquals(c.getString("title") + " / " + c.getString("query"), c.getBoolean("matches"),
                CloudSyncDuplicates.matchesProjectSearch(c.getString("title"), c.getString("query")))
        }
    }

    @Test
    fun limpezaIgualAoNodeEAoWindows() {
        val cases = fixture().getJSONArray("cleanup")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val arr = c.getJSONArray("items")
            val items = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                CloudSyncDuplicates.CleanupItem(o.getString("projectId"), o.getString("moduleId"), o.getString("title"), o.getString("contentKey"))
            }
            val expected = c.getJSONObject("expected")
            val plan = CloudSyncDuplicates.planDuplicateCleanup(items)
            assertEquals(c.getString("nome"), expected.getJSONArray("keep").strings(), plan.keep)
            assertEquals(c.getString("nome"), expected.getJSONArray("trash").strings(), plan.trash)
            assertEquals(c.getString("nome"), plan, CloudSyncDuplicates.planDuplicateCleanup(items.reversed()))
        }
    }

    @Test
    fun indexacaoSoRefazQuandoOProjetoMudaDeVerdade() {
        val root = Files.createTempDirectory("slt-ingest").toFile()
        try {
            val dir = File(root, "musica/m1").apply { File(this, "midias").mkdirs() }
            val voz = File(dir, "midias/voz.wav").apply { writeBytes("RIFF-voz".toByteArray()) }
            File(dir, "projeto.json").writeText(
                JSONObject()
                    .put("id", "m1")
                    .put("titulo", "Wolf")
                    .put("midias", JSONArray().put(JSONObject().put("id", "voz")))
                    .toString(),
            )
            val store = AndroidCloudSyncStore(root)
            assertEquals(1, store.ingestAllLocalProjects())
            // Abrir a tela de novo não reindexa nem cria revisão.
            assertEquals(0, store.ingestAllLocalProjects())

            // Arquivo solto que o projeto não usa (resto de outra versão) não conta como alteração.
            File(dir, "midias/sobra-antiga.wav").writeBytes("RIFF-sobra".toByteArray())
            assertEquals(0, store.ingestAllLocalProjects())

            // Edição real: a mídia referenciada mudou.
            voz.writeBytes("RIFF-voz-editada".toByteArray())
            voz.setLastModified(voz.lastModified() + 5_000L)
            assertEquals(1, store.ingestAllLocalProjects())
            assertEquals(0, store.ingestAllLocalProjects())
            val head = store.listProjects().single().headRevisionId

            // Instalação vinda da versão anterior (sem registro do disco): adota o disco como referência.
            File(root, "cloud-sync/disk-state.json").delete()
            assertEquals(0, store.ingestAllLocalProjects())
            assertEquals(head, store.listProjects().single().headRevisionId)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun assetsDoHead(root: File, projectId: String): List<String> {
        val cat = JSONObject(File(root, "cloud-sync/catalog.json").readText())
        val projs = cat.getJSONArray("projects")
        val head = (0 until projs.length()).map { projs.getJSONObject(it) }
            .first { it.getString("projectId") == projectId }.getString("headRevisionId")
        val assets = cat.getJSONObject("revisions").getJSONObject(head).getJSONArray("assets")
        return (0 until assets.length()).map { assets.getJSONObject(it).getString("sha256") }
    }

    @Test
    fun alteracaoPequenaNaoReleAsMidias() {
        val root = Files.createTempDirectory("slt-incremental").toFile()
        try {
            val dir = novoProjetoMusical(root, "m1", "Lithium")
            val voz = File(dir, "midias/voz.wav")
            voz.writeBytes("RIFF-voz-AAAA".toByteArray())
            val store = AndroidCloudSyncStore(root)
            assertEquals(1, store.ingestAllLocalProjects())
            val original = assetsDoHead(root, "m1")

            // Mudança de volume: só o projeto.json muda. A mídia (mesmo tamanho e data) não é relida:
            // o hash vem do cache, então nem um conteúdo trocado por fora com a mesma data seria lido.
            val data = voz.lastModified()
            voz.writeBytes("RIFF-voz-BBBB".toByteArray())
            voz.setLastModified(data)
            File(dir, "projeto.json").writeText(
                JSONObject().put("id", "m1").put("titulo", "Lithium").put("volume", 0.5)
                    .put("midias", JSONArray().put(JSONObject().put("id", "voz"))).toString(),
            )
            assertEquals(1, store.ingestAllLocalProjects())
            assertEquals(original, assetsDoHead(root, "m1"))

            // Mudança grande (nova mídia gravada, por exemplo uma faixa separada): só ela é lida.
            voz.setLastModified(data + 10_000L)
            File(dir, "midias/baixo.wav").writeBytes("RIFF-baixo".toByteArray())
            File(dir, "projeto.json").writeText(
                JSONObject().put("id", "m1").put("titulo", "Lithium").put("volume", 0.5)
                    .put("midias", JSONArray().put(JSONObject().put("id", "voz")).put(JSONObject().put("id", "baixo"))).toString(),
            )
            assertEquals(1, store.ingestAllLocalProjects())
            val depois = assetsDoHead(root, "m1")
            assertEquals(2, depois.size)
            assertTrue("Mídia com data nova é lida de novo", original.single() !in depois)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun marcarComoNaNuvem(root: File) {
        val f = File(root, "cloud-sync/catalog.json")
        val cat = JSONObject(f.readText())
        val projs = cat.getJSONArray("projects")
        for (i in 0 until projs.length()) projs.getJSONObject(i).put("syncState", "synced")
        f.writeText(cat.toString())
    }

    private fun novoProjetoMusical(root: File, id: String, titulo: String): File {
        val dir = File(root, "musica/$id").apply { File(this, "midias").mkdirs() }
        File(dir, "midias/voz.wav").writeBytes("RIFF-$id".toByteArray())
        File(dir, "projeto.json").writeText(
            JSONObject().put("id", id).put("titulo", titulo)
                .put("midias", JSONArray().put(JSONObject().put("id", "voz"))).toString(),
        )
        return dir
    }

    @Test
    fun excluirSoDesteAparelhoMantemNaNuvemEPermiteBaixarDeNovo() {
        val root = Files.createTempDirectory("slt-device").toFile()
        try {
            val dir = novoProjetoMusical(root, "m1", "Wolf")
            val store = AndroidCloudSyncStore(root)
            assertEquals(1, store.ingestAllLocalProjects())
            // Ainda não está na nuvem: "só deste aparelho" é recusado (perderia o projeto).
            assertEquals(false, store.listProjects().single().inCloud)
            assertEquals(false, store.removeFromDevice("m1"))
            assertEquals(true, dir.isDirectory)

            marcarComoNaNuvem(root)
            assertEquals(true, store.listProjects().single().inCloud)
            assertEquals(true, store.removeFromDevice("m1"))
            assertEquals(false, dir.exists())
            val p = store.listProjects().single()
            assertEquals("ACTIVE", p.lifecycle)
            assertEquals(false, p.onDevice)
            assertEquals("remoteOnly", p.syncState)
            // Nada a reenviar nem reindexar; a Lixeira não muda.
            assertEquals(0, store.ingestAllLocalProjects())
            assertEquals(0, store.listTrash().size)

            store.downloadToDevice("m1")
            val volta = store.listProjects().single()
            assertEquals(true, volta.onDevice)
            assertEquals("synced", volta.syncState)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun pastaApagadaNoEstudioViraSoNaNuvem() {
        val root = Files.createTempDirectory("slt-gone").toFile()
        try {
            val dir = novoProjetoMusical(root, "m2", "Drain You")
            val store = AndroidCloudSyncStore(root)
            assertEquals(1, store.ingestAllLocalProjects())
            marcarComoNaNuvem(root)
            val head = store.listProjects().single().headRevisionId

            dir.deleteRecursively()
            assertEquals(0, store.ingestAllLocalProjects())
            val p = store.listProjects().single()
            assertEquals(false, p.onDevice)
            assertEquals(head, p.headRevisionId)
            assertEquals("ACTIVE", p.lifecycle)

            // A pasta voltou (cópia manual): o projeto volta a ficar neste aparelho sem revisão nova.
            novoProjetoMusical(root, "m2", "Drain You")
            assertEquals(0, store.ingestAllLocalProjects())
            val q = store.listProjects().single()
            assertEquals(true, q.onDevice)
            assertEquals(head, q.headRevisionId)
        } finally {
            root.deleteRecursively()
        }
    }
    @Test
    fun juncaoDasCopiasIgualAoNodeEAoWindows() {
        val cases = fixture().getJSONArray("forkMerge")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val arr = c.getJSONArray("items")
            val items = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                CloudSyncDuplicates.ForkMergeItem(
                    o.getString("projectId"), o.getString("moduleId"), o.getString("title"),
                    o.getLong("editedAtMs"), o.optString("contentKey").ifEmpty { null },
                )
            }
            val expected = c.getJSONObject("expected")
            val plan = CloudSyncDuplicates.planForkMerge(items)
            val promo = expected.getJSONArray("promote")
            assertEquals(c.getString("nome"), promo.length(), plan.promote.size)
            for (k in 0 until promo.length()) {
                val e = promo.getJSONObject(k)
                assertEquals(
                    c.getString("nome"),
                    CloudSyncDuplicates.ForkPromotion(e.getString("fromProjectId"), e.getString("intoProjectId"), e.getString("title")),
                    plan.promote[k],
                )
            }
            assertEquals(c.getString("nome"), expected.getJSONArray("trash").strings(), plan.trash)
            assertEquals(c.getString("nome"), plan, CloudSyncDuplicates.planForkMerge(items.reversed()))
        }
        val lww = fixture().getJSONArray("lastWriterWins")
        for (i in 0 until lww.length()) {
            val c = lww.getJSONObject(i)
            val current = if (c.isNull("current")) null else c.getLong("current")
            assertEquals(c.getString("winner"), CloudSyncDuplicates.decideLastWriterWins(c.getLong("incoming"), current))
        }
    }

    private fun lerCatalogo(root: File): JSONObject = JSONObject(File(root, "cloud-sync/catalog.json").readText())

    @Test
    fun projetoExcluidoEditadoDepoisVoltaASerEnviado() {
        val root = Files.createTempDirectory("slt-lww").toFile()
        try {
            val dir = novoProjetoMusical(root, "dy", "Drain You")
            val store = AndroidCloudSyncStore(root)
            assertEquals(1, store.ingestAllLocalProjects())
            marcarComoNaNuvem(root)
            // Excluído de vez (como as cópias apagadas na Lixeira): a pasta continua no aparelho.
            store.moveToTrash("dy")
            store.purgeFromTrash("dy")
            val cat = lerCatalogo(root)
            val tomb = cat.getJSONArray("tombstones").getJSONObject(0)
            val purgedAt = java.time.Instant.parse(tomb.getString("purgedAt")).toEpochMilli()
            // Sem edição depois da exclusão: continua excluído.
            File(dir, "projeto.json").setLastModified(purgedAt - 60_000L)
            File(dir, "midias/voz.wav").setLastModified(purgedAt - 60_000L)
            assertEquals(0, store.ingestAllLocalProjects())
            assertTrue(store.listProjects().none { it.projectId == "dy" && it.lifecycle == "ACTIVE" })

            // Editado depois da exclusão: a última alteração vale e o projeto volta, sem cópia nova.
            File(dir, "projeto.json").writeText(
                JSONObject().put("id", "dy").put("titulo", "Drain You").put("volume", 0.8)
                    .put("midias", JSONArray().put(JSONObject().put("id", "voz"))).toString(),
            )
            File(dir, "projeto.json").setLastModified(purgedAt + 60_000L)
            assertEquals(1, store.ingestAllLocalProjects())
            val p = store.listProjects().single { it.projectId == "dy" }
            assertEquals("ACTIVE", p.lifecycle)
            assertTrue(p.syncState in setOf("queued", "localOnly"))
            assertEquals(0, lerCatalogo(root).getJSONArray("tombstones").length())
            assertEquals(1, store.listProjects().size)
            val head = lerCatalogo(root).getJSONObject("revisions").getJSONObject(p.headRevisionId!!)
            assertEquals(purgedAt + 60_000L, head.getJSONObject("extensions").getLong("editedAtMs"))
        } finally {
            root.deleteRecursively()
        }
    }
}
