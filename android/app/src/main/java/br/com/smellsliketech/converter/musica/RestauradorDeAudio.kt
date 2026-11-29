package br.com.smellsliketech.converter.musica

import org.json.JSONException
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Restaurar áudio com IA (experimental), versão 4: o diagnóstico e a medição do núcleo nativo
 * viram a cadeia por perfil (reparo em fluxo → cadeia pre → Apollo → cadeia post). Espelho de
 * packages/converter-core/restaurador.mjs, conferido pelos casos de restaurador-casos.json.
 * Conservador: cada etapa só liga se o diagnóstico pedir; o que a gravação perdeu não volta com
 * filtro; o Apollo, fora do perfil MP3, só roda quando os agudos param "em parede" (compressão).
 */
object RestauradorDeAudio {
    const val VERSAO = 4
    const val LOUDNESS_PADRAO = -14.0
    const val TETO_DBTP = -1.0

    /** As oitavas do diagnóstico e a referência antiga (dB ÷ 1 kHz), para quando não há a medição. */
    val OITAVAS = doubleArrayOf(31.5, 63.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
    private val SUFIXOS = listOf("31", "63", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
    val REFERENCIA_TONAL = doubleArrayOf(3.0, 5.0, 4.5, 2.5, 1.0, 0.0, -2.0, -4.5, -7.5, -13.0)
    /** A curva-alvo por terço (restaurador-curva.json; a mesma do núcleo e do JS). */
    val CURVA_ALVO = doubleArrayOf(13.3, 14.5, 8.5, 11.6, 9.5, 9.8, 10.8, 7.2, 8.4, 6.7, 5.2, 2.0, -1.7, -1.8, -4.6, -6.1, -6.8, -11.5, -15.6, -17.4, -20.1, -24.2, -28.2, -37.1, -43.5)

    data class Perfil(val id: String, val rotulo: String, val resumo: String)
    val PERFIS = listOf(
        Perfil("auto", "Automático", "Analisa e trata só o que encontrar, com cuidado."),
        Perfil("lossy", "MP3 / música comprimida", "Com a IA ligada, o Apollo refaz o que a compressão destruiu; depois, timbre e volume."),
        Perfil("live", "Show ao vivo / gravação de fã", "Ruído, zumbido, recorte e timbre. Não recria os agudos que o microfone não gravou."),
        Perfil("archive", "Fita, vinil ou gravação antiga", "Zumbido, estalos, chiado e timbre."),
        Perfil("manual", "Avançado (eu escolho)", "Você liga e dosa cada etapa."),
    )
    /** As etapas que o Avançado dosa (uma barra cada). */
    val ETAPAS = listOf(
        "compressao" to "Reparo de compressão por IA (Apollo)", "dc" to "Deslocamento DC", "zumbido" to "Zumbido da rede (50/60 Hz)", "estalos" to "Estalos e cliques",
        "recorte" to "Recorte (distorção por volume alto)", "ruido" to "Chiado e ruído de fundo",
        "grave" to "Ronco e vento (corte de grave)", "brilho" to "Brilho (agudos)",
        "transientes" to "Ataque e dinâmica (gravação esmagada)", "timbre" to "Equilíbrio tonal (graves, médios e agudos)",
    )
    private val ETAPAS_DO_RESULTADO = listOf("exciter" to "Harmônicos nos agudos (exciter)", "volume" to "Volume final (BS.1770) e teto de pico")
    val FORMATOS = listOf("wav-24", "flac", "wav-32f", "mp3")

    data class Opcoes(val perfil: String = "auto", val intensidade: Int = 35, val preservarAmbiencia: Int = 80,
                      val formato: String = "wav-24", val etapas: Map<String, Int> = ETAPAS.associate { it.first to 0 }, val relatorio: Boolean = false,
                      val ia: Boolean = false, val manterVolume: Boolean = false) {
        fun paraJson(): JSONObject = JSONObject().put("perfil", perfil).put("intensidade", intensidade).put("preservarAmbiencia", preservarAmbiencia)
            .put("formato", formato).put("etapas", JSONObject(etapas)).put("relatorio", relatorio).put("ia", ia).put("manterVolume", manterVolume)
    }

    /** O reparo de compressão por IA (Apollo) e quanto dele entra na mistura. */
    data class EtapaDeIa(val modelo: String, val mistura: Double, val corteHz: Double)

    data class Problema(val gravidade: Double, val confianca: Double, val hz: Double? = null, val parede: Boolean = false, val desvioDb: Double = 0.0)
    data class Avaliacao(val problemas: Map<String, Problema>, val recomendacoes: List<String>, val avisos: List<String>, val semDefeitos: Boolean)
    /** As duas metades da cadeia (PARAMETROS_DA_CADEIA_PRE e _POS). */
    data class Cadeia(val pre: Map<String, Double>, val pos: Map<String, Double>)
    /**
     * O plano. [parametros]: o reparo em fluxo (só estalos, brilho e transientes no v4), que roda
     * primeiro quando [reparo]. [cadeia]: a cadeia offline. [ia]: o Apollo, entre as metades.
     */
    data class Plano(val perfil: String, val etapas: List<Pair<String, Double>>, val parametros: Map<String, Double>,
                     val avisos: List<String>, val semMudanca: Boolean, val avaliacao: Avaliacao, val ia: EtapaDeIa? = null,
                     val perfilAplicado: String = perfil, val reparo: Boolean = false,
                     val cadeia: Cadeia = Cadeia(emptyMap(), emptyMap()))

    private fun limitar(v: Double, a: Double, b: Double) = min(b, maxOf(a, v))
    // Como o Math.round do JavaScript (metade para cima), para os três núcleos baterem.
    private fun arredondar(v: Double) = floor(v * 1e4 + 0.5) / 1e4
    private fun inteiro(v: Double) = floor(v + 0.5).toInt()

    private fun numero(o: JSONObject?, k: String, padrao: Double): Double {
        val v = o?.opt(k) ?: return padrao
        val d = when (v) { is Number -> v.toDouble(); is String -> v.toDoubleOrNull(); else -> null }
        return if (d != null && d.isFinite()) d else padrao
    }

    fun lerOpcoes(texto: String?): Opcoes {
        val o = try { if (texto.isNullOrBlank()) JSONObject() else JSONObject(texto) } catch (_: JSONException) {
            throw IllegalArgumentException("As opções da restauração estão corrompidas. Escolha de novo.")
        }
        val perfil = o.optString("perfil").takeIf { p -> PERFIS.any { it.id == p } } ?: "auto"
        val e = o.optJSONObject("etapas")
        val etapas = ETAPAS.associate { (id, _) -> id to limitar(inteiro(numero(e, id, 0.0)).toDouble(), if (id == "brilho") -100.0 else 0.0, 100.0).toInt() }
        val formato = o.optString("formato").takeIf { it in FORMATOS } ?: "wav-24"
        // v4: padrão −14 LUFS; só "true" mantém o loudness da entrada (como o JS).
        return Opcoes(perfil, limitar(inteiro(numero(o, "intensidade", 35.0)).toDouble(), 0.0, 100.0).toInt(),
            limitar(inteiro(numero(o, "preservarAmbiencia", 80.0)).toDouble(), 0.0, 100.0).toInt(), formato, etapas, o.opt("relatorio") == true, o.opt("ia") == true,
            o.opt("manterVolume") == true)
    }

    private fun Map<String, Double>.v(k: String) = this[k] ?: 0.0
    private fun Map<String, Double>.tem(k: String) = this[k]?.isFinite() == true

    /**
     * A medição da cadeia, ou a aproximação pelo diagnóstico (sem a ABI 1.5): "parede × rampa",
     * plateia e terços ficam desconhecidos (NaN / −200), como o medidaOuReserva do JS.
     */
    fun medidaOuReserva(d: Map<String, Double>, m: Map<String, Double>?): Pair<Map<String, Double>, Boolean> {
        if (m != null && m.tem("lufs")) return m to true
        val r = linkedMapOf(
            "lufs" to (if (d.tem("rmsDb")) d.v("rmsDb") - 0.7 else -200.0), "picoVerdadeiroDb" to d.v("picoDb"), "overs" to (if (d.v("picoDb") > 0) 1.0 else 0.0),
            "bandaHz" to d.v("bandaHz"), "quedaNaBordaDb" to Double.NaN, "zumbidoHz" to d.v("zumbidoHz"), "zumbidoDb" to Double.NaN, "plateia" to 0.0,
        )
        for (f in NucleoNativo.TERCOS) r["terco$f"] = -200.0
        return r to false
    }

    private fun banda(d: Map<String, Double>, m: Map<String, Double>) = if (m.v("bandaHz") > 0) m.v("bandaHz") else d.v("bandaHz")

    private fun paredeDeCodec(d: Map<String, Double>, m: Map<String, Double>): Boolean {
        val nyquist = d.v("taxa") / 2
        val b = banda(d, m)
        if (!(b > 0) || b >= 0.95 * nyquist || b >= 19500) return false
        if (!m.tem("quedaNaBordaDb")) return b < 0.85 * nyquist && b < 17000
        return m.v("quedaNaBordaDb") >= 25
    }

    private fun desvioPorTerco(m: Map<String, Double>): Double? {
        var soma = 0.0
        var n = 0
        for (i in 1..21) {
            val f = NucleoNativo.TERCOS[i].toDouble()
            val k = "terco${NucleoNativo.TERCOS[i]}"
            if (!m.tem(k) || m.v(k) < -60 || (m.v("bandaHz") > 0 && f > 0.9 * m.v("bandaHz"))) continue
            val x = m.v(k) - CURVA_ALVO[i]
            soma += x * x
            n += 1
        }
        return if (n >= 10) sqrt(soma / n) else null
    }

    private fun oitavaValida(d: Map<String, Double>, i: Int): Boolean {
        val k = "oitava${SUFIXOS[i]}"
        return d.tem(k) && d.v(k) > -59 && (!(d.v("bandaHz") > 0) || OITAVAS[i] <= 0.9 * d.v("bandaHz"))
    }

    private fun desvioPorOitava(d: Map<String, Double>): Double? {
        var soma = 0.0
        var n = 0
        for (i in 1..8) {
            if (!oitavaValida(d, i)) continue
            val x = d.v("oitava${SUFIXOS[i]}") - REFERENCIA_TONAL[i]
            soma += x * x
            n += 1
        }
        return if (n >= 5) sqrt(soma / n) else null
    }

    /** A estabilidade dos agudos nas bandas que o arquivo tem; com banda curta, a de 4–8 kHz (item 5). */
    private fun estabilidadeDosAgudos(d: Map<String, Double>, b: Double): Double? {
        fun dentro(k: String, topo: Double) = d.tem(k) && d.v(k) > -59 && (!(b > 0) || topo <= b * 1.05)
        val altas = listOf("estabilidade8k" to 12000.0, "estabilidade12k" to 16000.0).filter { (k, topo) -> dentro(k, topo) }
        if (altas.isNotEmpty()) return altas.maxOf { d.v(it.first) }
        return if (dentro("estabilidade4k", 8000.0)) d.v("estabilidade4k") else null
    }

    fun avaliar(d: Map<String, Double>, medida: Map<String, Double>? = null): Avaliacao {
        val (m, real) = medidaOuReserva(d, medida)
        val nyquist = d.v("taxa") / 2
        val b = banda(d, m)
        val recorte = if (d.v("recorte") > 1e-4) limitar(log10(d.v("recorte") / 1e-4) / 2, 0.0, 1.0) else 0.0
        val zumbido = if (m.tem("zumbidoDb")) limitar((m.v("zumbidoDb") - 5) / 10, 0.0, 1.0) else limitar((d.v("zumbidoDb") - 6) / 14, 0.0, 1.0)
        val zumbidoHz = if (real && (m.v("zumbidoHz") == 50.0 || m.v("zumbidoHz") == 60.0)) m.v("zumbidoHz") else d.v("zumbidoHz")
        val plano = limitar((d.v("planuraDoRuido") - 0.15) / 0.45, 0.0, 1.0)
        val ruido = limitar((d.v("pisoDeRuidoDb") + 70) / 30, 0.0, 1.0) * plano
        val estalos = limitar((d.v("estalosPorMinuto") - 3) / 40, 0.0, 1.0)
        val dc = limitar((abs(d.v("dc")) - 0.003) / 0.027, 0.0, 1.0)
        val bandaCurta = if (b > 0 && b < 0.85 * nyquist && b < 17000) limitar((17000 - b) / 7000, 0.0, 1.0) else 0.0
        val parede = paredeDeCodec(d, m)
        val limitado = if (d.tem("limiteDb") && d.v("limiteDb") > -60)
            limitar((16 - d.v("cristaDb")) / 7, 0.0, 1.0) * limitar((14 - (d.v("limiteDb") - d.v("rmsDb"))) / 6, 0.0, 1.0) * limitar((15 - d.v("dinamicaDb")) / 6, 0.0, 1.0) else 0.0
        val estabilidade = estabilidadeDosAgudos(d, b)
        val chiado = if (estabilidade == null) 0.0 else limitar((estabilidade + 12) / 8, 0.0, 1.0)
        val desvio = if (real) desvioPorTerco(m) else desvioPorOitava(d)
        // Acima de 12 dB de desvio não é uma mixagem (voz sozinha, um tom, instrumento solo): não se equaliza.
        val timbre = if (desvio == null || desvio > 12) 0.0 else limitar((desvio - 4) / 3.5, 0.0, 1.0)
        val plateia = if (real) limitar((m.v("plateia") - 0.25) / 0.3, 0.0, 1.0) else 0.0
        val problemas = mapOf(
            "recorte" to Problema(arredondar(recorte), if (d.v("picoDb") > -1) 0.8 else 0.6),
            "zumbido" to Problema(arredondar(zumbido), if (real) 0.85 else 0.7, zumbidoHz),
            "ruido" to Problema(arredondar(ruido), arredondar(0.4 + 0.4 * plano)),
            "estalos" to Problema(arredondar(estalos), 0.6),
            "dc" to Problema(arredondar(dc), 0.9),
            "banda" to Problema(arredondar(bandaCurta), if (real) 0.8 else 0.5, floor(b + 0.5), parede),
            "limitado" to Problema(arredondar(limitado), 0.5),
            "chiado" to Problema(arredondar(chiado), 0.6),
            "timbre" to Problema(arredondar(timbre), 0.5, desvioDb = if (desvio == null) 0.0 else arredondar(desvio)),
            "plateia" to Problema(arredondar(plateia), if (real) 0.6 else 0.0),
        )
        val recomendacoes = listOf("recorte", "zumbido", "ruido", "chiado", "estalos", "dc", "timbre").filter { problemas.getValue(it).gravidade >= 0.15 }
        val avisos = mutableListOf("o_diagnostico_nao_garante_a_origem")
        if (bandaCurta >= 0.15) avisos += if (parede) "banda_cortada_por_compressao" else "banda_limitada"
        if (d.v("silencio") > 0.9) avisos += "quase_silencio"
        if (m.v("overs") > 0) avisos += "picos_acima_de_0_dbfs"
        return Avaliacao(problemas, recomendacoes, avisos, recomendacoes.isEmpty())
    }

    private fun perfilDoAutomatico(a: Avaliacao): String {
        fun g(id: String) = a.problemas.getValue(id).gravidade
        if (a.problemas.getValue("banda").parede && g("banda") >= 0.15) return "lossy"
        if (g("plateia") >= 0.15) return "live"
        if (listOf("zumbido", "chiado", "ruido", "estalos", "recorte").any { g(it) >= 0.15 }) return "archive"
        return "leve"
    }

    fun planejar(d: Map<String, Double>, opcoes: Opcoes, medida: Map<String, Double>? = null): Plano {
        val (m, _) = medidaOuReserva(d, medida)
        val avaliacao = avaliar(d, medida)
        val p = linkedMapOf<String, Double>().apply { NucleoNativo.PARAMETROS_DO_REPARO.forEach { put(it, 0.0) } }
        val pre = linkedMapOf<String, Double>().apply { NucleoNativo.PARAMETROS_DA_CADEIA_PRE.forEach { put(it, 0.0) } }
        val pos = linkedMapOf<String, Double>().apply { NucleoNativo.PARAMETROS_DA_CADEIA_POS.forEach { put(it, 0.0) } }
        val avisos = avaliacao.avisos.toMutableList()
        val s = opcoes.intensidade / 100.0
        fun g(id: String) = avaliacao.problemas.getValue(id).gravidade
        val b = banda(d, m)
        val parede = avaliacao.problemas.getValue("banda").parede
        val hum = if (avaliacao.problemas.getValue("zumbido").hz == 60.0) 60.0 else 50.0
        val nivel = min(1.0, 10.0.pow(d.v("picoDb") / 20)) * 0.995
        var aplicado = opcoes.perfil
        var usarApollo = false
        var mistura = 1.0

        if (opcoes.perfil == "manual") {
            val e = opcoes.etapas
            fun et(id: String) = e[id] ?: 0
            if (et("dc") > 0) pre["hpfHz"] = 20.0
            if (et("grave") > 0) pre["hpfHz"] = arredondar(20 + 0.4 * et("grave"))
            if (et("zumbido") > 0) { pre["dehum"] = 1.0; pre["humHz"] = hum }
            if (et("recorte") > 0) pre["declip"] = 1.0
            pre["ruido"] = et("ruido") / 100.0
            // Item 3: o interpolador de estalos não roda sem detecção.
            if (et("estalos") > 0) {
                if (d.v("estalosPorMinuto") >= 3) p["estalos"] = et("estalos") / 100.0 else avisos += "estalos_nao_detectados"
            }
            p["arDb"] = 6.0 * et("brilho") / 100
            // Item 8: transientes só aqui, e começam em 0.
            p["transientes"] = et("transientes") / 100.0
            if (p.v("transientes") > 0) {
                p["entradaDb"] = arredondar(-(maxOf(0.0, d.v("picoDb") + 1.5) + 9 * p.v("transientes")))
                p["recorte"] = p.v("transientes")
                p["nivelDoRecorte"] = if (d.tem("limiteDb") && d.v("limiteDb") > -40) 10.0.pow((d.v("limiteDb") + p.v("entradaDb") - 2) / 20) else nivel * 10.0.pow(p.v("entradaDb") / 20)
            }
            pos["eq"] = et("timbre") / 100.0
            if (et("compressao") > 0) { usarApollo = true; mistura = et("compressao") / 100.0 }
            else if (opcoes.ia) usarApollo = true
            if (usarApollo && !parede) avisos += if (g("banda") >= 0.15) "apollo_em_gravacao_de_microfone" else "apollo_com_banda_cheia"
        } else if (s > 0) {
            val f = limitar(0.4 + 1.2 * s, 0.0, 1.0)
            if (opcoes.perfil == "auto") aplicado = perfilDoAutomatico(avaliacao)
            val perfil = aplicado
            val ruidoMedido = maxOf(g("ruido"), g("chiado"))
            when (perfil) {
                "lossy" -> {
                    if (g("dc") > 0) pre["hpfHz"] = 20.0
                    if (g("zumbido") >= 0.15) { pre["dehum"] = 1.0; pre["humHz"] = hum }
                    pos["eq"] = arredondar(limitar(0.7 + 0.3 * s, 0.0, 1.0))
                    if (opcoes.ia) usarApollo = true else avisos += "reparo_de_compressao_por_ia_desligado"
                }
                "live", "archive" -> {
                    pre["hpfHz"] = 30.0
                    if (g("zumbido") >= 0.15) { pre["dehum"] = 1.0; pre["humHz"] = hum }
                    if (g("recorte") >= 0.15) pre["declip"] = 1.0
                    if (ruidoMedido >= 0.15) pre["ruido"] = arredondar((if (perfil == "live") 0.3 else 0.5) * f)
                    if (perfil == "archive" && g("estalos") >= 0.15 && g("limitado") < 0.15) p["estalos"] = arredondar(limitar(g("estalos") * f, 0.0, 1.0))
                    pos["eq"] = arredondar(if (perfil == "live") f else 0.7 * f)
                    // Item 11: o Apollo não roda em microfone ou fita achando que é codec.
                    if (opcoes.ia && parede) usarApollo = true else if (opcoes.ia) avisos += "apollo_so_em_compressao"
                    if (!usarApollo && b >= 7000 && b < 13000) pos["exciter"] = 1.0
                    if (perfil == "live") avisos += "show_nao_recria_agudos"
                }
                else -> {
                    if (g("dc") > 0) pre["hpfHz"] = 20.0
                    if (g("timbre") >= 0.25) pos["eq"] = arredondar(0.4 * f)
                    if (opcoes.ia && parede) usarApollo = true
                }
            }
            if (pos.v("eq") > 0 && g("timbre") < 0.15 && perfil != "lossy") pos["eq"] = arredondar(pos.v("eq") * 0.5)
            val desvio = avaliacao.problemas.getValue("timbre").desvioDb
            if (!(desvio > 0) || desvio > 12) pos["eq"] = 0.0
            mistura = min(1.0, 0.4 + s)
            if (perfil == "lossy" || perfil == "leve") mistura = 1.0
        } else if (opcoes.ia && (opcoes.perfil == "lossy" || parede)) {
            // Intensidade zero com a IA ligada: o Apollo roda sozinho (ligado é usado), e só ele.
            usarApollo = true
            if (opcoes.perfil == "auto") aplicado = "lossy"
        }

        val corte = (floor(((if (b > 0) b else 16000.0) - 3000) / 100 + 0.5) * 100).coerceIn(4000.0, 16000.0)
        val ia = if (usarApollo) EtapaDeIa("apollo", arredondar(mistura), corte) else null
        for (k in p.keys.toList()) p[k] = arredondar(p.getValue(k))
        for (k in pre.keys.toList()) pre[k] = arredondar(pre.getValue(k))
        for (k in pos.keys.toList()) pos[k] = arredondar(pos.getValue(k))
        val reparo = p.v("estalos") > 0 || p.v("arDb") != 0.0 || p.v("transientes") > 0
        val ativos = mutableListOf<Pair<String, Double>>()
        if (ia != null) ativos += "compressao" to ia.mistura
        if (pre.v("hpfHz") > 0) ativos += if (pre.v("hpfHz") > 25) "grave" to pre.v("hpfHz") else "dc" to 1.0
        if (pre.v("dehum") > 0) ativos += "zumbido" to 1.0
        if (p.v("estalos") > 0) ativos += "estalos" to p.v("estalos")
        if (pre.v("declip") > 0 || p.v("recorte") > 0) ativos += "recorte" to 1.0
        if (pre.v("ruido") > 0) ativos += "ruido" to pre.v("ruido")
        if (p.v("arDb") != 0.0) ativos += "brilho" to p.v("arDb")
        if (p.v("transientes") > 0) ativos += "transientes" to p.v("transientes")
        if (pos.v("eq") > 0) ativos += "timbre" to pos.v("eq")
        if (pos.v("exciter") > 0) ativos += "exciter" to 1.0
        // Item 7: amostras acima de 0 dBFS sem mais nada a fazer: só o teto, no loudness da entrada.
        val lufs = m.v("lufs")
        val soOTeto = ativos.isEmpty() && m.v("overs") > 0 && (opcoes.perfil == "manual" || s > 0) && lufs.isFinite() && lufs > -70
        val semMudanca = ativos.isEmpty() && !soOTeto
        when {
            soOTeto -> {
                pos["alvoLufs"] = arredondar(lufs)
                pos["tetoDbtp"] = TETO_DBTP
                ativos += "volume" to pos.v("alvoLufs")
            }
            !semMudanca -> {
                // Item 12: sempre com alvo de loudness (o Avançado não sai 20 LU mais baixo) e teto.
                pos["alvoLufs"] = if (opcoes.manterVolume && lufs.isFinite() && lufs > -70) arredondar(lufs) else LOUDNESS_PADRAO
                pos["tetoDbtp"] = TETO_DBTP
                ativos += "volume" to pos.v("alvoLufs")
            }
            else -> avisos += if (opcoes.perfil == "manual" || s == 0.0) "nada_ligado" else "sem_defeitos_suficientes"
        }
        return Plano(opcoes.perfil, ativos, p, avisos, semMudanca, avaliacao, ia, aplicado, reparo, Cadeia(pre, pos))
    }

    private val TEXTOS = mapOf(
        "o_diagnostico_nao_garante_a_origem" to "O diagnóstico mede o arquivo; não garante como ele foi gravado ou comprimido.",
        "banda_limitada" to "Os agudos param cedo e descem aos poucos (microfone ou fita): o que não foi gravado não volta com filtros nem com o Apollo.",
        "banda_cortada_por_compressao" to "Os agudos param de repente, como na compressão (MP3/AAC): o Apollo, se ligado, refaz parte deles.",
        "quase_silencio" to "O áudio é quase todo silêncio.",
        "picos_acima_de_0_dbfs" to "O arquivo tem amostras acima de 0 dBFS: o teto final de pico verdadeiro as traz para baixo.",
        "reparo_de_compressao_por_ia_desligado" to "O reparo de compressão por IA (Apollo) está desligado: este perfil faz só a limpeza, o timbre e o volume. Ligue a IA para refazer o que a compressão destruiu.",
        "apollo_so_em_compressao" to "O Apollo não foi usado: os agudos desta gravação descem aos poucos (microfone ou fita), e ele só refaz o que a compressão cortou.",
        "apollo_com_banda_cheia" to "Os agudos desta gravação já vão até o fim: o Apollo vai rodar como você pediu, mas tem pouco a refazer.",
        "apollo_em_gravacao_de_microfone" to "Os agudos descem aos poucos (microfone ou fita): o Apollo vai rodar como você pediu, mas ele foi feito para compressão e pode não ajudar.",
        "show_nao_recria_agudos" to "Melhora ruído, zumbido, recorte e timbre; não recria os agudos que o microfone não gravou.",
        "estalos_nao_detectados" to "Nenhum estalo foi detectado: a remoção de estalos ficou desligada para não criar estalos novos.",
        "saida_quase_silenciosa" to "O resultado ficou quase em silêncio: a restauração foi descartada e o original não mudou.",
        "volume_nao_alcancado" to "O volume pedido não coube sem passar do teto de pico: o resultado ficou um pouco mais baixo.",
        "sem_defeitos_suficientes" to "O diagnóstico não encontrou defeitos suficientes para recomendar uma restauração: o áudio sai como entrou.",
        "nada_ligado" to "Nenhuma etapa ligada: o áudio sai como entrou.",
    )

    fun textoDoAviso(id: String) = TEXTOS[id] ?: id
    fun rotuloDaEtapa(id: String) = (ETAPAS + ETAPAS_DO_RESULTADO).firstOrNull { it.first == id }?.second ?: id

    private val PT = java.util.Locale.forLanguageTag("pt-BR")
    private fun f1(v: Double) = if (v.isFinite()) "%.1f".format(PT, v) else "?"
    private fun kHz(hz: Double) = "${"%.1f".format(PT, hz / 1000)} kHz"

    fun resumo(d: Map<String, Double>, medida: Map<String, Double>? = null): String {
        val a = avaliar(d, medida)
        val (m, real) = medidaOuReserva(d, medida)
        fun forca(g: Double) = if (g >= 0.66) "forte" else if (g >= 0.33) "médio" else "leve"
        val nomes = mapOf("recorte" to "Recorte", "zumbido" to "Zumbido de ${a.problemas.getValue("zumbido").hz?.toInt()} Hz", "ruido" to "Ruído de fundo", "chiado" to "Chiado nos agudos",
            "estalos" to "Estalos", "dc" to "Deslocamento DC", "timbre" to "Timbre desequilibrado")
        val achados = a.recomendacoes.map { "${nomes.getValue(it)} (${forca(a.problemas.getValue(it).gravidade)})" }.toMutableList()
        if (a.problemas.getValue("plateia").gravidade >= 0.15) achados += "Plateia (show ao vivo)"
        val pb = a.problemas.getValue("banda")
        val banda = if ((pb.hz ?: 0.0) > 0) " · agudos até ~${kHz(pb.hz!!)}${if (pb.gravidade >= 0.15) (if (pb.parede) " (corte de compressão)" else " (microfone ou fita)") else ""}" else ""
        val volume = if (real) " · ${f1(m.v("lufs"))} LUFS · pico ${f1(m.v("picoVerdadeiroDb"))} dBTP" else " · pico ${f1(d.v("picoDb"))} dBFS"
        return "${achados.ifEmpty { listOf("Sem defeitos fortes") }.joinToString(" · ")}$banda$volume · piso de ruído ${d.v("pisoDeRuidoDb").toInt()} dB"
    }

    /** As medidas do resultado ao lado das da entrada (item 9; como resumoAntesEDepois do JS). */
    fun antesEDepois(antes: Map<String, Double>, depois: Map<String, Double>, medidaAntes: Map<String, Double>? = null, medidaDepois: Map<String, Double>? = null): String {
        val partes = mutableListOf<String>()
        if (medidaAntes != null && medidaDepois != null && medidaAntes.tem("lufs") && medidaDepois.tem("lufs")) {
            partes += "volume ${f1(medidaAntes.v("lufs"))} → ${f1(medidaDepois.v("lufs"))} LUFS"
            partes += "pico ${f1(medidaAntes.v("picoVerdadeiroDb"))} → ${f1(medidaDepois.v("picoVerdadeiroDb"))} dBTP"
            if (medidaAntes.v("bandaHz") > 0 && medidaDepois.v("bandaHz") > 0) partes += "agudos até ${kHz(medidaAntes.v("bandaHz"))} → ${kHz(medidaDepois.v("bandaHz"))}"
            if (medidaAntes.tem("zumbidoDb") && medidaAntes.v("zumbidoDb") > 5) partes += "zumbido ${f1(medidaAntes.v("zumbidoDb"))} → ${f1(medidaDepois.v("zumbidoDb"))} dB"
        } else {
            partes += "pico ${f1(antes.v("picoDb"))} → ${f1(depois.v("picoDb"))} dBFS"
        }
        partes += "piso de ruído ${f1(antes.v("pisoDeRuidoDb"))} → ${f1(depois.v("pisoDeRuidoDb"))} dB"
        partes += "crista ${f1(antes.v("cristaDb"))} → ${f1(depois.v("cristaDb"))} dB"
        return partes.joinToString(" · ")
    }

    /** O que foi feito, pelos relatórios da cadeia e do reparo (item 10). */
    fun oQueFoiFeito(plano: Plano, pre: Map<String, Double>?, pos: Map<String, Double>?, estalos: Double = 0.0): String {
        val feito = mutableListOf<String>()
        plano.ia?.let { feito += "Apollo (mistura ${Math.round(it.mistura * 100)}%, acima de ${kHz(it.corteHz)})" }
        if (plano.cadeia.pre.v("hpfHz") > 25) feito += "corte de grave em ${plano.cadeia.pre.v("hpfHz").toInt()} Hz"
        if (estalos > 0) feito += "${estalos.toInt()} estalos removidos"
        if (pre != null && pre.v("filtrosDeZumbido") > 0) feito += "zumbido de ${pre.v("zumbidoHz").toInt()} Hz ${f1(pre.v("zumbidoAntesDb"))} → ${f1(pre.v("zumbidoDepoisDb"))} dB (${pre.v("filtrosDeZumbido").toInt()} filtros)"
        else if (plano.cadeia.pre.v("dehum") > 0) feito += "zumbido fraco demais para filtrar"
        if (pre != null && pre.v("recortes") > 0) feito += "${pre.v("recortes").toInt()} recortes refeitos"
        if (plano.cadeia.pre.v("ruido") > 0 && pre != null) feito += "ruído ${f1(pre.v("ruidoDb"))} dB em média"
        if (pos != null && pos.v("eqMaximoDb") >= 0.1) feito += "equilíbrio tonal até ${f1(pos.v("eqMaximoDb"))} dB"
        if (pos != null && pos.v("exciter") > 0) feito += "harmônicos nos agudos"
        if (pos != null) {
            val g = pos.v("ganhoDb")
            feito += "volume ${f1(pos.v("lufsAntes"))} → ${f1(pos.v("lufsDepois"))} LUFS (${if (g >= 0) "+" else ""}${f1(g)} dB)"
            if (pos.v("limitadorDb") < -0.1) feito += "limitador ${f1(pos.v("limitadorDb"))} dB"
            feito += "pico ${f1(pos.v("picoVerdadeiroDb"))} dBTP"
        }
        return feito.joinToString(" · ")
    }

    /** Quanto faltou para o loudness pedido (item 2), em LU; 0 quando chegou. */
    fun faltouParaOVolume(plano: Plano, pos: Map<String, Double>?): Double {
        if (pos == null || !(plano.cadeia.pos.v("alvoLufs") < 0)) return 0.0
        val falta = plano.cadeia.pos.v("alvoLufs") - pos.v("lufsDepois")
        return if (falta > 0.5) arredondar(falta) else 0.0
    }

    /** Item 12: o resultado quase em silêncio frente à entrada (RMS 20 dB abaixo). */
    fun saidaQuaseSilenciosa(rmsEntradaDb: Double, rmsSaidaDb: Double) =
        rmsEntradaDb.isFinite() && rmsEntradaDb > -80 && (!rmsSaidaDb.isFinite() || rmsSaidaDb < rmsEntradaDb - 20)

    fun nomeDoRestaurado(nome: String, extensao: String) = "${nome.substringBeforeLast('.').ifEmpty { "audio" }}-restaurado.$extensao"
}
