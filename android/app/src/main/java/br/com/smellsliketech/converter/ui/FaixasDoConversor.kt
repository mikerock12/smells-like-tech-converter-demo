package br.com.smellsliketech.converter.ui

import br.com.smellsliketech.converter.traduzNumerada
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.smellsliketech.converter.conversao.Opcoes
import br.com.smellsliketech.converter.musica.BibliotecaDaMusica
import br.com.smellsliketech.converter.musica.GrupoDoPacote
import br.com.smellsliketech.converter.musica.MasterDaMusica
import br.com.smellsliketech.converter.musica.PacoteDeFaixas
import br.com.smellsliketech.converter.musica.PedidoDoPacote
import br.com.smellsliketech.converter.musica.ProblemaNoPacote
import br.com.smellsliketech.converter.musica.RoFormer
import br.com.smellsliketech.converter.musica.SeparacaoDaMusica
import br.com.smellsliketech.converter.traduz
import kotlinx.coroutines.launch

/**
 * O que gerar e como soar, antes de separar (ferramentas experimentais do conversor): o
 * modelo, os arquivos do .zip (cada um junta as faixas marcadas), o formato, o volume final e
 * os efeitos de cada faixa — o mesmo editor do estúdio musical. No vídeo, o que fica no áudio.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AjustesDasFaixas(video: Boolean, opcoes: Opcoes, mudar: (Opcoes) -> Unit) {
    val contexto = LocalContext.current
    val biblioteca = remember(contexto) { BibliotecaDaMusica(contexto.applicationContext) }
    var revisao by remember { mutableStateOf(0) }
    val rockLocal = remember(revisao) { biblioteca.rockPrecisionLocal }
    val guitarraLocal = remember(revisao) { biblioteca.temEspecialistaRock("guitarra") }
    var avisoModelo by remember { mutableStateOf("") }
    var operando by remember { mutableStateOf(false) }
    var progresso by remember { mutableStateOf(0.0) }
    val escopo = rememberCoroutineScope()
    fun alterarModelo(excluir: Boolean, especialista: String? = null) {
        if (operando) return
        operando = true
        progresso = 0.0
        avisoModelo = ""
        escopo.launch {
            try {
                val mostrar: (Double) -> Unit = { fracao -> escopo.launch { if (operando) progresso = fracao } }
                if (excluir) biblioteca.excluirRock(especialista)
                else if (especialista != null) biblioteca.garantirEspecialistaRock(especialista, mostrar)
                else biblioteca.garantirRock(mostrar)
                avisoModelo = if (excluir) "Modelo excluído." else "Modelo baixado e verificado."
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { avisoModelo = e.message ?: "Não foi possível instalar o modelo." }
            finally { revisao++; operando = false }
        }
    }
    val pedido = remember(opcoes.pacote) {
        try { PacoteDeFaixas.lerPedido(opcoes.pacote, manterPadrao = if (video) "resto" else null) }
        catch (_: ProblemaNoPacote) { PacoteDeFaixas.lerPedido(null, manterPadrao = if (video) "resto" else null) }
    }
    // Grupos em edição podem ficar inválidos por um momento (sem faixa, sem nome): guardados à parte.
    var grupos by remember(opcoes.pacote) { mutableStateOf(pedido.grupos) }
    val modelo = PacoteDeFaixas.modelo(pedido.modelo)!!
    fun gravar(novo: PedidoDoPacote) = mudar(opcoes.copy(pacote = novo.paraJson().toString()))
    fun gravarGrupos(novos: List<GrupoDoPacote>) {
        grupos = novos
        if (PacoteDeFaixas.problemas(pedido.modelo, novos).isEmpty()) gravar(pedido.copy(grupos = novos))
    }
    var alvo by rememberSaveable { mutableStateOf(if (video) "master" else "vozes") }
    var verEfeitos by rememberSaveable { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(traduz("Experimental: a separação por IA nunca é perfeita e pode levar vários minutos (o RoFormer, bem mais). Continua com a tela apagada ou em outro app, com o andamento na notificação."),
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        Text(traduz("Modelo de separação"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PacoteDeFaixas.MODELOS.filter { it.modo != RoFormer.ROCK ||
                (!video || it.id == RoFormer.ROCK) && RoFormer.disponivel && ("guitarra_base" !in it.faixas || guitarraLocal) }.forEach { m ->
                val pode = m.id != "roformer" || RoFormer.disponivel
                FilterChip(selected = m.id == pedido.modelo, enabled = pode, onClick = {
                    val configuracao = PacoteDeFaixas.configuracao(m.id).let { base ->
                        base.copy(faixas = base.faixas.map { f -> pedido.configuracao.faixas.firstOrNull { it.id == f.id } ?: f }, master = pedido.configuracao.master)
                    }
                    val novos = if (video) listOf(PacoteDeFaixas.grupoDoVideo(m.id, pedido.manter ?: "resto"))
                        else if (m.modo == RoFormer.ROCK || modelo.modo == RoFormer.ROCK) PacoteDeFaixas.combinacoes(m.id)[0].grupos
                        else grupos.map { g -> g.copy(faixas = g.faixas.filter { it in m.faixas }) }.filter { it.faixas.isNotEmpty() }.ifEmpty { PacoteDeFaixas.combinacoes(m.id)[0].grupos }
                    gravar(pedido.copy(modelo = m.id, configuracao = configuracao, grupos = novos))
                }, label = { Text(traduz(m.rotulo), fontSize = 12.sp) })
            }
        }
        if (modelo.modo == RoFormer.ROCK && RoFormer.disponivel) {
            OutlinedButton(onClick = { alterarModelo(rockLocal) }, enabled = !operando) {
                Text(traduz(if (rockLocal) "Excluir modelo baixado" else "Baixar e instalar Rock Precision"))
            }
            if (operando) Text(traduz("Baixando · {0}", "${(progresso * 100).toInt()}%"))
            if (avisoModelo.isNotEmpty()) Dica(traduz(avisoModelo))
            if (!video && !guitarraLocal) Dica(traduz("Baixe o modelo de guitarra base e solo para ativar esta divisão."))
            if (!video) EspecialistasRock(biblioteca, revisao, operando) { chave, excluir -> alterarModelo(excluir, chave) }
        }
        Dica(traduz(modelo.resumo) + if (!RoFormer.disponivel) " " + traduz("O RoFormer precisa de um celular de 64 bits.") else "")
        TratamentoDasFaixas(pedido.modelo, pedido.tratamento) { t -> gravar(pedido.copy(tratamento = t)) }

        if (video) {
            Text(traduz("O que fica no áudio do vídeo"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("resto" to "Tirar a voz, manter o resto", "voz" to "Manter só a voz").forEach { (id, rotulo) ->
                    FilterChip(selected = (pedido.manter ?: "resto") == id, onClick = { gravar(pedido.copy(manter = id, grupos = listOf(PacoteDeFaixas.grupoDoVideo(pedido.modelo, id)))) },
                        label = { Text(traduzNumerada(rotulo), fontSize = 12.sp) })
                }
            }
        } else {
            Text(traduz("Começar de uma combinação pronta"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PacoteDeFaixas.combinacoes(pedido.modelo).forEach { c ->
                    FilterChip(selected = c.grupos == grupos, onClick = { gravarGrupos(c.grupos) }, label = { Text(traduzNumerada(c.rotulo), fontSize = 12.sp) })
                }
            }
            Text(traduz("Arquivos dentro do .zip ({0})", grupos.size), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            grupos.forEachIndexed { i, g ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(g.nome, { nome -> gravarGrupos(grupos.mapIndexed { k, x -> if (k == i) x.copy(nome = nome.take(60)) else x }) },
                                label = { Text(traduz("Arquivo {0}", i + 1)) }, singleLine = true, modifier = Modifier.weight(1f))
                            TextButton(onClick = { gravarGrupos(grupos.filterIndexed { k, _ -> k != i }) }, enabled = grupos.size > 1) { Text(traduz("Tirar")) }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            modelo.faixas.forEach { f ->
                                FilterChip(selected = f in g.faixas, onClick = {
                                    val faixas = if (f in g.faixas) g.faixas - f else modelo.faixas.filter { it == f || it in g.faixas }
                                    val automatico = g.nome == PacoteDeFaixas.nomeDoGrupo(g.faixas, modelo)
                                    gravarGrupos(grupos.mapIndexed { k, x -> if (k == i) GrupoDoPacote(if (automatico) PacoteDeFaixas.nomeDoGrupo(faixas, modelo) else x.nome, faixas) else x })
                                }, label = { Text(traduzNumerada(PacoteDeFaixas.rotulo(f)), fontSize = 12.sp) })
                            }
                        }
                    }
                }
            }
            OutlinedButton(onClick = { gravarGrupos(grupos + GrupoDoPacote("Arquivo ${grupos.size + 1}", emptyList())) }, enabled = grupos.size < PacoteDeFaixas.MAXIMO_DE_ARQUIVOS) { Text(traduz("+ Arquivo")) }
            PacoteDeFaixas.problemas(pedido.modelo, grupos).forEach { Text(traduzNumerada(it), color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            val formatos = MasterDaMusica.FORMATOS.filter { it.id in setOf("wav-24", "wav-16", "flac", "mp3", "aac", "opus") }
            Text(traduz("Formato dos arquivos"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                formatos.forEach { f -> FilterChip(selected = f.id == pedido.formato, onClick = { gravar(pedido.copy(formato = f.id)) }, label = { Text(traduzNumerada(f.rotulo), fontSize = 12.sp) }) }
            }
        }

        Text(traduz("Volume final"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MasterDaMusica.PRESETS.forEach { p -> FilterChip(selected = p.id == pedido.master, onClick = { gravar(pedido.copy(master = p.id)) }, label = { Text(traduzNumerada(p.rotulo), fontSize = 12.sp) }) }
        }

        OutlinedButton(onClick = { verEfeitos = !verEfeitos }, Modifier.fillMaxWidth()) {
            Text(if (video) traduz("Efeitos e equalização no áudio que fica") else traduz("Efeitos e equalização de cada faixa"))
        }
        if (verEfeitos) {
            Dica(if (video) "Escolha Master para mexer no áudio inteiro que fica no vídeo, ou uma faixa para mexer só nela."
                else "Cada faixa leva os próprios efeitos para todos os arquivos em que entra. O Master vale para todos os arquivos.")
            EditorDeEfeitosMusicais(pedido.configuracao, alvo, { alvo = it }, rolar = false) { _, f -> gravar(pedido.copy(configuracao = f(pedido.configuracao))) }
        }
        Dica(if (pedido.modelo != "spleeter") "Pode haver vazamento entre as faixas. Comece por um trecho curto." else SeparacaoDaMusica.AVISO)
        Dica("Separar músicas de outras pessoas não muda os direitos autorais delas: use em gravações suas ou que você tem direito de usar.")
    }
}

/**
 * A mesma qualidade das faixas do estúdio musical, antes de misturar: refinar os agudos,
 * reduzir o ruído, restaurar por instrumento e acelerar.
 */
@Composable
private fun TratamentoDasFaixas(modelo: String, t: br.com.smellsliketech.converter.musica.TratamentoDoPacote,
                                mudar: (br.com.smellsliketech.converter.musica.TratamentoDoPacote) -> Unit) {
    val contexto = androidx.compose.ui.platform.LocalContext.current
    Text(traduz("Qualidade das faixas (como no estúdio musical)"), fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, fontSize = 13.sp)
    @Composable
    fun Chave(texto: String, dica: String, ligado: Boolean, habilitado: Boolean = true, aoMudar: (Boolean) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(traduz(texto), fontSize = 13.sp)
                Dica(dica)
            }
            androidx.compose.material3.Switch(checked = ligado && habilitado, onCheckedChange = aoMudar, enabled = habilitado)
        }
    }
    val roformer = modelo != "spleeter"
    Chave("Refinar agudos (experimental)", if (roformer) "Refaz os agudos de cada faixa pela energia de todas: menos pratos e chiado vazando na voz." else "Divide a oitava de cima pela energia da mistura.",
        t.refinarAgudos, !roformer || br.com.smellsliketech.converter.musica.NucleoNativo.temRefinoDeAgudos) { mudar(t.copy(refinarAgudos = it)) }
    Chave("Reduzir ruído", "Em cada faixa separada: chiado e ruído constante que a separação deixa.", t.reduzirRuido) { mudar(t.copy(reduzirRuido = it)) }
    Text(traduz("Restauração por instrumento ({0}%)", t.restauracao), fontSize = 13.sp)
    androidx.compose.material3.Slider(t.restauracao.toFloat(), { mudar(t.copy(restauracao = it.toInt())) }, valueRange = 0f..100f, steps = 19,
        enabled = br.com.smellsliketech.converter.musica.NucleoNativo.disponivel)
    // A aceleração do Android é o NNAPI (só o Spleeter, float32); o RoFormer INT8 roda nos núcleos rápidos.
    Chave("Aceleração de hardware (experimental)", if (roformer) "O RoFormer usa os núcleos rápidos do processador; o acelerador de IA (NNAPI) não roda o modelo INT8."
        else "Acelerador de IA do celular (NNAPI: Snapdragon, MediaTek e outros), sem perder precisão. Se o celular recusar, separa na CPU.",
        t.aceleracao, !roformer) {
        br.com.smellsliketech.converter.conversao.Processadores.ligarAcelerador(contexto, it)
        mudar(t.copy(aceleracao = it))
    }
}

/**
 * Liga o acelerador de IA do aparelho (NNAPI: Snapdragon, MediaTek, Exynos, Tensor) para o
 * Spleeter. Experimental: depende do driver de cada celular; se ele recusar, roda na CPU.
 */
@Composable
internal fun AceleradorDoAparelho() {
    val contexto = androidx.compose.ui.platform.LocalContext.current
    var ligado by remember { mutableStateOf(br.com.smellsliketech.converter.conversao.Processadores.aceleradorLigado(contexto)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(traduz("Usar o acelerador de IA do celular (experimental)"), fontSize = 13.sp)
            Dica("Snapdragon, MediaTek e outros, pelo NNAPI do Android, sem perder precisão. Se o celular não aceitar, separa na CPU como sempre.")
        }
        androidx.compose.material3.Switch(checked = ligado, onCheckedChange = {
            ligado = it
            br.com.smellsliketech.converter.conversao.Processadores.ligarAcelerador(contexto, it)
        })
    }
}


@Composable
internal fun EspecialistasRock(biblioteca: BibliotecaDaMusica, revisao: Int, operando: Boolean, alterar: (String, Boolean) -> Unit) {
    if (!biblioteca.suportaDryPaint) return
    val modelos = remember(biblioteca, revisao) {
        listOf("dueto" to "Duas vozes (Dry Paint)", "guitarra" to "Guitarra base e solo (Dry Paint)").map { (chave, rotulo) ->
            Triple(chave, "$rotulo · ${biblioteca.especialistasRock.getValue(chave).bytes / 1_000_000} MB", biblioteca.especialistaRockInstalado(chave))
        }
    }
    for ((chave, rotulo, instalado) in modelos) {
        OutlinedButton(onClick = { alterar(chave, instalado) }, enabled = !operando) {
            Text(traduz(if (instalado) "Excluir {0}" else "Baixar {0}", rotulo))
        }
    }
    Text(traduz("Modelos Dry Paint por Dry Paint Dealer Undr, distribuídos com crédito ao autor."), fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}
