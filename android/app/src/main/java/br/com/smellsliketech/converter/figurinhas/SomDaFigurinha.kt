package br.com.smellsliketech.converter.figurinhas

import java.util.Locale
import kotlin.math.pow

/**
 * O som de uma figurinha: de onde veio, o trecho usado e os efeitos de edição rápida.
 *
 * O contrato de WhatsApp/stickers (Android, Sticker sounds) aceita até 10 s
 * para os dois tipos. Só o trecho processado vai para o provedor.
 * Kotlin puro, sem nada do Android: as contas e o comando do FFmpeg são testados na JVM.
 */
data class SomDaFigurinha(
    val origem: Origem,
    /** Nome do arquivo bruto dentro da pasta do projeto (o original, nunca alterado). */
    val arquivoOriginal: String,
    val inicio: Double = 0.0,
    val duracao: Double = DURACAO_PADRAO,
    val efeitos: EfeitosDoSom = EfeitosDoSom(),
    /** Crédito e licença quando veio da galeria livre (Openverse/Wikimedia Commons). */
    val credito: String? = null,
    /**
     * Com [Origem.VIDEO], a camada de vídeo cujo áudio acompanha a figurinha ("principal" ou o id
     * da camada). O trecho não é escolhido à parte: segue o corte da camada, para o som tocar
     * sempre nas mesmas minutagens da cena.
     */
    val camada: String? = null,
    /** Com [Origem.DUBLAGEM] de um vídeo, o segundo do vídeo em que o arquivo dublado começa. */
    val desde: Double = 0.0,
) {
    enum class Origem { GALERIA, CATALOGO_LIVRE, GRAVACAO, VIDEO, DUBLAGEM }

    /** O som acompanha o trecho de uma camada de vídeo (o áudio dela ou a dublagem dele). */
    val doVideo: Boolean get() = origem == Origem.VIDEO || (origem == Origem.DUBLAGEM && camada != null)
    val dublado: Boolean get() = origem == Origem.DUBLAGEM

    companion object {
        const val DURACAO_MAX = 10.0
        const val DURACAO_PADRAO = 3.0
        const val TAXA = 48_000
        const val MIME = "audio/ogg"
        const val BITRATE_KBPS = 32
        const val MAX_BYTES = 1_000_000
    }

    /** O trecho dentro do que cabe na figurinha. */
    fun normalizado(duracaoDaFonte: Double): SomDaFigurinha {
        val max = SomDaFigurinha.DURACAO_MAX
        val ini = inicio.coerceIn(0.0, (duracaoDaFonte - 0.1).coerceAtLeast(0.0))
        val dur = duracao.coerceIn(0.1, minOf(max, (duracaoDaFonte - ini).coerceAtLeast(0.1)))
        return copy(inicio = ini, duracao = dur, efeitos = efeitos.normalizado())
    }
}

/** Timbres prontos: "deixar engraçado" sem precisar entender de equalizador. */
enum class Timbre(val rotulo: String) {
    NORMAL("Normal"), GRAVE("Grave"), AGUDO("Agudo"), RADIO("Rádio antigo"), TELEFONE("Telefone"), MEGAFONE("Megafone")
}

data class EfeitosDoSom(
    val reduzirRuido: Boolean = false,
    /** Semitons, de −12 a +12, sem mudar a velocidade. */
    val tom: Double = 0.0,
    /** 0,5× a 2×, sem mudar o tom. */
    val velocidade: Double = 1.0,
    val timbre: Timbre = Timbre.NORMAL,
    /** 0 a 1. */
    val reverb: Double = 0.0,
    val eco: Double = 0.0,
    val tremolo: Double = 0.0,
    val robotico: Boolean = false,
    /** 0 a 2 (100% = 1). */
    val volume: Double = 1.0,
) {
    fun normalizado() = copy(
        tom = tom.coerceIn(-12.0, 12.0), velocidade = velocidade.coerceIn(0.5, 2.0),
        reverb = reverb.coerceIn(0.0, 1.0), eco = eco.coerceIn(0.0, 1.0), tremolo = tremolo.coerceIn(0.0, 1.0),
        volume = volume.coerceIn(0.0, 2.0),
    )

    val semEfeito: Boolean get() = this == EfeitosDoSom()
}

/** Atalhos de um toque: cada um é só uma combinação dos ajustes acima, editável depois. */
enum class PresetDoSom(val rotulo: String, val efeitos: EfeitosDoSom) {
    ORIGINAL("Original", EfeitosDoSom()),
    ESQUILO("Esquilo", EfeitosDoSom(tom = 8.0, velocidade = 1.15)),
    MONSTRO("Monstro", EfeitosDoSom(tom = -7.0, velocidade = 0.9, reverb = 0.3)),
    ROBO("Robô", EfeitosDoSom(robotico = true, timbre = Timbre.MEGAFONE)),
    CAVERNA("Caverna", EfeitosDoSom(reverb = 0.9, eco = 0.4)),
    RADIO("Rádio", EfeitosDoSom(timbre = Timbre.RADIO, reduzirRuido = true)),
    CAMERA_LENTA("Câmera lenta", EfeitosDoSom(velocidade = 0.6, tom = -3.0)),
    ACELERADO("Acelerado", EfeitosDoSom(velocidade = 1.8)),
    TREMIDO("Tremido", EfeitosDoSom(tremolo = 0.8)),
}

object EdicaoDoSom {
    private fun n(valor: Double) = String.format(Locale.ROOT, "%.4f", valor).trimEnd('0').trimEnd('.')

    /** A cadeia de filtros do FFmpeg (todos LGPL e presentes no FFmpeg do app). */
    fun filtros(efeitos: EfeitosDoSom, taxa: Int = SomDaFigurinha.TAXA): String {
        val e = efeitos.normalizado()
        val etapas = mutableListOf("aresample=$taxa", "aformat=channel_layouts=mono")
        if (e.reduzirRuido) etapas += "afftdn=nf=-25"
        if (e.tom != 0.0) {
            // Tom sem mudar a duração: acelera a taxa e devolve o tempo com atempo.
            val fator = 2.0.pow(e.tom / 12.0)
            etapas += "asetrate=${(taxa * fator).toInt()}"
            etapas += "aresample=$taxa"
            etapas += atempo(1.0 / fator)
        }
        if (e.velocidade != 1.0) etapas += atempo(e.velocidade)
        when (e.timbre) {
            Timbre.NORMAL -> Unit
            Timbre.GRAVE -> etapas += "equalizer=f=120:t=q:w=1:g=8,lowpass=f=4000"
            Timbre.AGUDO -> etapas += "highpass=f=400,equalizer=f=4000:t=q:w=1:g=6"
            Timbre.RADIO -> etapas += "highpass=f=300,lowpass=f=3400,acompressor=threshold=0.1:ratio=4"
            Timbre.TELEFONE -> etapas += "highpass=f=500,lowpass=f=2500"
            Timbre.MEGAFONE -> etapas += "highpass=f=600,lowpass=f=3000,acrusher=bits=10:mix=0.4"
        }
        if (e.robotico) etapas += "afftfilt=real='hypot(re,im)*sin(0)':imag='hypot(re,im)*cos(0)':win_size=512:overlap=0.75"
        if (e.tremolo > 0) etapas += "tremolo=f=7:d=${n(0.2 + 0.75 * e.tremolo)}"
        if (e.eco > 0) etapas += "aecho=0.8:${n(0.5 + 0.4 * e.eco)}:${(250 + 350 * e.eco).toInt()}:${n(0.25 + 0.4 * e.eco)}"
        if (e.reverb > 0) {
            val r = e.reverb
            etapas += "aecho=0.8:0.9:${(40 + 30 * r).toInt()}|${(70 + 50 * r).toInt()}|${(110 + 80 * r).toInt()}:${n(0.25 * r)}|${n(0.2 * r)}|${n(0.15 * r)}"
        }
        if (e.volume != 1.0) etapas += "volume=${n(e.volume)}"
        etapas += "alimiter=limit=0.95"
        return etapas.joinToString(",")
    }

    /** O atempo aceita 0,5× a 2× por etapa; fora disso, encadeia. */
    fun atempo(fator: Double): String {
        var resto = fator
        val partes = mutableListOf<String>()
        while (resto > 2.0 && partes.size < 4) { partes += "atempo=2"; resto /= 2.0 }
        while (resto < 0.5 && partes.size < 4) { partes += "atempo=0.5"; resto /= 0.5 }
        partes += "atempo=${n(resto)}"
        return partes.joinToString(",")
    }

    /** Duração do resultado depois da velocidade (o tom não muda a duração). */
    fun duracaoFinal(som: SomDaFigurinha) = som.duracao / som.efeitos.normalizado().velocidade

    /**
     * O áudio de uma camada de vídeo, em laço com a animação: começa no início do corte da
     * camada e dura o mesmo que um ciclo da figurinha. Quando a cena acaba antes do ciclo
     * (a camada some e a composição continua), o restante fica em silêncio. Assim, a cada
     * repetição, o som recomeça junto com o primeiro quadro.
     */
    fun trechoDoVideo(som: SomDaFigurinha, inicioDaCamada: Double, fimDaCamada: Double, laco: Double): SomDaFigurinha {
        val ciclo = laco.coerceIn(0.1, SomDaFigurinha.DURACAO_MAX)
        val ini = inicioDaCamada.coerceAtLeast(0.0)
        val cena = (fimDaCamada - ini).coerceAtLeast(0.1)
        return som.copy(inicio = ini, duracao = minOf(cena, ciclo).coerceIn(0.1, SomDaFigurinha.DURACAO_MAX))
    }

    /**
     * Os argumentos do FFmpeg: corta o trecho, aplica os efeitos e grava Ogg Opus mono, sem
     * capa de vídeo (sem `-vn` o FFmpeg pode embutir um fluxo Theora e o WhatsApp descarta o som).
     */
    fun comando(entrada: String, saida: String, som: SomDaFigurinha, laco: Double? = null): List<String> {
        val max = SomDaFigurinha.DURACAO_MAX
        // Em laço com a animação, o resultado tem exatamente um ciclo: completa com silêncio
        // (apad) ou corta o que passar, mesmo depois de mudar a velocidade.
        val ciclo = laco?.coerceIn(0.1, max)
        val final = ciclo ?: minOf(max, duracaoFinal(som))
        val cadeia = filtros(som.efeitos) + if (ciclo != null) ",apad" else ""
        return listOf(
            "-hide_banner", "-y",
            "-ss", n(som.inicio), "-t", n(som.duracao),
            "-i", entrada,
            "-vn", "-map", "0:a:0", "-map_metadata", "-1", "-map_chapters", "-1",
            "-af", cadeia,
            "-t", n(final),
            "-c:a", "libopus", "-b:a", "${SomDaFigurinha.BITRATE_KBPS}k", "-ac", "1", "-ar", "${SomDaFigurinha.TAXA}",
            "-application", "audio",
            "-f", "ogg", saida,
        )
    }

    /**
     * Guarda só o áudio do trecho da camada de vídeo, para o projeto reabrir com o mesmo som
     * (o vídeo guardado no projeto é mudo). O arquivo começa no início do corte, como o vídeo.
     */
    fun comandoDoAudioDoTrecho(video: String, saida: String, inicio: Double, segundos: Double): List<String> = listOf(
        "-hide_banner", "-y",
        "-ss", n(inicio.coerceAtLeast(0.0)), "-t", n(segundos.coerceIn(0.1, SomDaFigurinha.DURACAO_MAX)),
        "-i", video,
        "-vn", "-map", "0:a:0", "-map_metadata", "-1", "-map_chapters", "-1",
        "-c:a", "aac", "-b:a", "192k",
        "-f", "mp4", saida,
    )
}
