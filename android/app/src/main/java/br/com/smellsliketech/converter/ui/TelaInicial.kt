package br.com.smellsliketech.converter.ui

import br.com.smellsliketech.converter.documento.EditorDeDocumentoActivity
import androidx.compose.ui.platform.LocalContext
import br.com.smellsliketech.converter.traduz

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.smellsliketech.converter.licenca.Acesso

/** Um caminho da tela inicial: o que é e, em uma frase, o que dá para fazer. */
private data class Caminho(val icone: String, val titulo: String, val descricao: String, val destaque: Boolean, val abrir: () -> Unit)

/**
 * A primeira tela do app: em vez de começar por "Escolher arquivos", diz o que o app faz e
 * leva cada pessoa direto ao caminho certo. A oficina de conversão e o estúdio são as duas
 * grandes portas; transcrever, narrar e figurinhas ficam visíveis porque são os pedidos
 * mais comuns e ninguém os acharia dentro de "converter".
 */
@Composable
fun TelaInicial(
    situacao: Acesso.Situacao,
    abrirLicenca: () -> Unit,
    converter: () -> Unit,
    player: () -> Unit,
    estudio: () -> Unit,
    musica: () -> Unit,
    imagem: () -> Unit,
    mesmoVolume: () -> Unit,
    transcrever: () -> Unit,
    narrar: () -> Unit,
    figurinhas: () -> Unit,
    cloudSync: () -> Unit,
    modelos: () -> Unit,
) {
    val contexto = LocalContext.current
    val caminhos = listOf(
        Caminho("▶", "SLT Player", traduz("Abra áudio, vídeo, imagem, PDF ou texto deste aparelho."), false, player),
        Caminho("▧", traduz("Estúdio de imagem"), traduz("Edite fotos e texto em camadas e salve um projeto .sltimage."), false, imagem),
        Caminho("⇄", traduz("Converter uma mídia"), traduz("Troque o formato, comprima, corte ou junte vídeos, áudios, imagens, PDFs e documentos."), true, converter),
        Caminho("✦", traduz("Estúdio de Vídeo"), traduz("Monte vídeo, GIF, imagem ou áudio para Instagram, TikTok, YouTube, WhatsApp e outras redes: cortes, textos e música."), true, estudio),
        Caminho("♫", traduz("Criação musical"), traduz("Grave várias faixas ouvindo as outras, separe voz, bateria e baixo por IA, mixe com efeitos e exporte."), false, musica),
        Caminho("¶", traduz("Editor de documentos"), traduz("Escreva e formate textos com títulos, listas, tabelas, imagens, formas e gráficos. Exporte para Word e PDF."), false,
            { EditorDeDocumentoActivity.abrir(contexto) }),
        Caminho("≋", traduz("Mesmo volume nas músicas"), traduz("Escolha a pasta da sua playlist e deixe todas as músicas no mesmo volume."), false, mesmoVolume),
        Caminho("✎", traduz("Transcrever áudio ou vídeo"), traduz("A fala vira texto ou legenda, sem enviar nada para a nuvem."), false, transcrever),
        Caminho("♪", traduz("Narrar um texto"), traduz("Seu texto vira áudio com vozes naturais em português."), false, narrar),
        Caminho("☺", traduz("Figurinhas do WhatsApp"), traduz("Imagens, GIFs e vídeos viram figurinhas, com recorte, texto e fundo removido."), false, figurinhas),
        Caminho("☁", traduz("SLT Cloud"), traduz("Sincronize projetos no seu Google Drive, restaure da lixeira de 90 dias ou exporte backups .sltbackup."), false, cloudSync),
    )
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 300.dp),
            modifier = Modifier.fillMaxSize().safeDrawingPadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("SMELLS LIKE TECH", color = MaterialTheme.colorScheme.secondary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Text(traduz("CONVERTER"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, letterSpacing = 3.sp)
                    }
                    val (texto, alerta) = when (situacao) {
                        is Acesso.Situacao.Unificada, is Acesso.Situacao.Ativa, is Acesso.Situacao.Comprada, is Acesso.Situacao.Assinada -> "Licença ativa" to false
                        is Acesso.Situacao.Teste -> (if (situacao.diasRestantes == 1) traduz("Teste: 1 dia") else traduz("Teste: {0} dias", situacao.diasRestantes.toString())) to false
                        Acesso.Situacao.TesteAcabou -> "Teste acabou" to true
                    }
                    OutlinedButton(onClick = abrirLicenca, border = BorderStroke(1.dp, if (alerta) Cores.amarelo else Cores.borda)) {
                        Text(traduz(texto), fontSize = 12.sp, color = if (alerta) Cores.amarelo else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                // Aviso discreto: a sincronização ao abrir segue em segundo plano; os detalhes ficam no SLT Cloud.
                IndicadorDoSltCloud(Modifier.clickable(onClick = cloudSync))
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(traduz("O que você quer fazer?"), fontSize = 26.sp, fontWeight = FontWeight.SemiBold, lineHeight = 30.sp)
                    Text(
                        traduz("Tudo acontece no celular: nenhum arquivo é enviado para a internet."),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 14.sp,
                    )
                    SeletorDeIdioma()
                    br.com.smellsliketech.converter.player.AjusteDoEspectro()
                }
            }
            caminhos.forEach { caminho -> item(key = caminho.titulo) { CartaoDoCaminho(caminho) } }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.TextButton(onClick = modelos) { Text(traduz("Modelos de transcrição")) }
                }
            }
        }
    }
}

@Composable
private fun CartaoDoCaminho(caminho: Caminho) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = caminho.abrir),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, if (caminho.destaque) Cores.laranja else Cores.borda),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Surface(shape = RoundedCornerShape(12.dp), color = if (caminho.destaque) Cores.laranja else Cores.borda, modifier = Modifier.size(44.dp)) {
                androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
                    Text(caminho.icone, fontSize = 22.sp, color = if (caminho.destaque) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(traduz(caminho.titulo), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(traduz(caminho.descricao), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 17.sp)
            }
        }
    }
}
