package br.com.smellsliketech.converter.conversao

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecuperacaoDeTrabalhoTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun fechamentoAbruptoPreservaConversaoEOpcoesParaRetomada() {
        val dir = tempFolder.newFolder("crash")
        val opcoes = Opcoes(
            formato = "mp4",
            alturaDoVideo = 720,
            qualidadeDoVideo = 55,
            removerAudio = true,
        )
        val entradas = listOf(EntradaRecuperavel("content://media/video/1", "aula.mp4", Tipo.VIDEO.name, 42_000L))

        val antesDaQueda = RecuperacaoDeTrabalho(dir)
        antesDaQueda.registrarConversao("job-1", Ferramenta.VIDEO_COMPRIMIR, opcoes, entradas)
        antesDaQueda.atualizarProgresso("job-1", 40, "Convertendo…")

        // Reabre em uma nova instância simulando reinício do processo após crash/queda de bateria.
        val aposReabrir = RecuperacaoDeTrabalho(dir)
        val pendentes = aposReabrir.pendentes()
        assertEquals(1, pendentes.size)
        val r = pendentes.first()
        assertEquals(RecuperacaoDeTrabalho.ESTADO_RODANDO, r.estado)
        assertEquals(40, r.progresso)
        assertEquals("Convertendo…", r.etapa)
        assertEquals(Ferramenta.VIDEO_COMPRIMIR.name, r.ferramenta)
        assertEquals(1, r.entradas.size)
        assertEquals("aula.mp4", r.entradas.first().nome)

        val opcoesReconstruidas = OpcoesJson.desserializar(r.opcoesJson!!)
        assertNotNull(opcoesReconstruidas)
        assertEquals("mp4", opcoesReconstruidas!!.formato)
        assertEquals(720, opcoesReconstruidas.alturaDoVideo)
        assertEquals(55, opcoesReconstruidas.qualidadeDoVideo)
        assertTrue(opcoesReconstruidas.removerAudio)
    }

    @Test
    fun pausarParaContinuarDepoisNaoEhApagadoAoCancelarWorkers() {
        val dir = tempFolder.newFolder("pause")
        val store = RecuperacaoDeTrabalho(dir)
        store.registrarOperacao("cloud-backup", RecuperacaoDeTrabalho.TIPO_CLOUD_BACKUP, "Backup SLT Cloud", "cloud")
        store.atualizarProgresso("cloud-backup", 65, "Enviando ao Google Drive")

        val pausados = store.marcarTodosPausadosParaRetomar()
        assertEquals(1, pausados)

        // Simula o finally do serviço de segundo plano cancelado ao fechar: não deve apagar o checkpoint pausado.
        store.concluir("cloud-backup")

        val reaberto = RecuperacaoDeTrabalho(dir)
        val pendentes = reaberto.pendentes()
        assertEquals(1, pendentes.size)
        assertEquals(RecuperacaoDeTrabalho.ESTADO_PAUSADO, pendentes.first().estado)
        assertEquals(65, pendentes.first().progresso)
    }

    @Test
    fun trabalhoVivoNoMesmoProcessoNaoDisparaAvisoFalsoDeQueda() {
        val dir = tempFolder.newFolder("live")
        val store = RecuperacaoDeTrabalho(dir)
        store.registrarOperacao("cloud-sync", RecuperacaoDeTrabalho.TIPO_CLOUD_SYNC, "Sincronizando SLT Cloud", "cloud")

        assertTrue(store.pendentes(excluirIds = setOf("cloud-sync")).isEmpty())
    }

    @Test
    fun conclusaoNormalRemoveRegistroEArquivoCorrompidoNaoQuebra() {
        val dir = tempFolder.newFolder("clean")
        val store = RecuperacaoDeTrabalho(dir)
        store.registrarOperacao("ext-1", RecuperacaoDeTrabalho.TIPO_EXTERNO, "Exportando vídeo", "estudio")
        assertEquals(1, store.pendentes().size)

        store.concluir("ext-1")
        assertTrue(store.pendentes().isEmpty())

        File(dir, "recovery-journal.json").writeText("{ json quebrado")
        val recuperado = RecuperacaoDeTrabalho(dir)
        assertTrue(recuperado.pendentes().isEmpty())
    }
}
