package br.com.smellsliketech.converter.conversao

import android.content.Context
import br.com.smellsliketech.converter.conversao.ffmpeg.Ffmpeg
import br.com.smellsliketech.converter.musica.BibliotecaDaMusica
import br.com.smellsliketech.converter.musica.NucleoNativo
import br.com.smellsliketech.converter.musica.RestauradorDeAudio

/**
 * Restaurar áudio com IA (experimental) no conversor: diagnóstico, medição, plano e a cadeia do
 * v4 no núcleo nativo, neste celular, e o arquivo no formato pedido. O original não muda. Roda no serviço
 * em primeiro plano da fila, então continua com a tela apagada ou em outro app.
 */
object RestauradorNoConversor {
    suspend fun restaurar(context: Context, entrada: Entrada, opcoes: Opcoes, aoAvancar: (Int) -> Unit): Resultado {
        if (!NucleoNativo.temRestaurador) throw ErroDeConversao("O restaurador precisa do núcleo de áudio deste aparelho, que não carregou.")
        val pedido = try { RestauradorDeAudio.lerOpcoes(opcoes.restauracao) } catch (e: IllegalArgumentException) { throw ErroDeConversao(e.message ?: "Opções inválidas.") }
        return Ffmpeg.comCopia(context, entrada) { copia ->
            val biblioteca = BibliotecaDaMusica(context)
            val extensao = when (pedido.formato) { "flac" -> "flac"; "mp3" -> "mp3"; else -> "wav" }
            val saida = Saida.temporario(context, extensao)
            try {
                val r = biblioteca.restaurarAudio(copia, saida, pedido) { _, f -> aoAvancar((f * 100).toInt().coerceIn(0, 99)) }
                val nome = RestauradorDeAudio.nomeDoRestaurado(entrada.nome, extensao)
                // Item 10: o cartão diz o que foi feito (pelos relatórios), com as medidas de antes e depois.
                val plano = r.plano
                val avisos = plano.avisos.filter { it != "o_diagnostico_nao_garante_a_origem" }.map(RestauradorDeAudio::textoDoAviso).toMutableList()
                val faltou = RestauradorDeAudio.faltouParaOVolume(plano, r.relatorioPos)
                if (faltou > 0) avisos += "${RestauradorDeAudio.textoDoAviso("volume_nao_alcancado")} Faltaram ${"%.1f".format(java.util.Locale.forLanguageTag("pt-BR"), faltou)} LU."
                r.segundosDoApollo?.let { avisos += "O Apollo levou ${it.toInt()} s neste celular." }
                val nota = if (plano.semMudanca) "${RestauradorDeAudio.textoDoAviso(plano.avisos.last())} ${RestauradorDeAudio.resumo(r.diagnostico, r.medida)}"
                    else "Restaurado: ${plano.etapas.joinToString { RestauradorDeAudio.rotuloDaEtapa(it.first) }}" +
                        " · Feito: ${RestauradorDeAudio.oQueFoiFeito(plano, r.relatorioPre, r.relatorioPos, r.estatisticas?.getOrNull(0)?.toDouble() ?: 0.0)}" +
                        " · Encontrado: ${RestauradorDeAudio.resumo(r.diagnostico, r.medida)}" +
                        " · Antes → depois: ${RestauradorDeAudio.antesEDepois(r.diagnostico, r.depois, r.medida, r.medidaDepois)}" +
                        (if (avisos.isNotEmpty()) " · ${avisos.joinToString(" ")}" else "") + " · experimental"
                Saida.gravarArquivo(context, nome, Mimes.de(extensao), saida).copy(nota = nota)
            } catch (e: IllegalStateException) {
                throw ErroDeConversao(e.message ?: "Não foi possível restaurar este áudio.", e)
            } finally {
                saida.delete()
            }
        }
    }
}
