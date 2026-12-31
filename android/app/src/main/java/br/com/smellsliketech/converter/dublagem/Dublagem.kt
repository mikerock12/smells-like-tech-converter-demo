package br.com.smellsliketech.converter.dublagem

import android.content.Context
import android.net.Uri
import br.com.smellsliketech.converter.conversao.Entrada
import br.com.smellsliketech.converter.conversao.ErroDeConversao
import br.com.smellsliketech.converter.conversao.Kokoro
import br.com.smellsliketech.converter.conversao.KokoroCallback
import br.com.smellsliketech.converter.conversao.Mimes
import br.com.smellsliketech.converter.conversao.Opcoes
import br.com.smellsliketech.converter.conversao.Processadores
import br.com.smellsliketech.converter.conversao.Resultado
import br.com.smellsliketech.converter.conversao.Saida
import br.com.smellsliketech.converter.conversao.ffmpeg.Ffmpeg
import br.com.smellsliketech.converter.musica.BibliotecaDaMusica
import br.com.smellsliketech.converter.musica.EscritorDeWav
import br.com.smellsliketech.converter.musica.FonteWav
import br.com.smellsliketech.converter.player.Fala
import br.com.smellsliketech.converter.player.FerramentasDeTexto
import br.com.smellsliketech.converter.player.LegendaAutomatica
import br.com.smellsliketech.converter.player.LegendasSalvas
import br.com.smellsliketech.converter.traduz
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Dublagem no aparelho, com a mesma receita do Windows e do site: separa a voz, entende as falas,
 * descobre quem fala, traduz, cria as vozes e mistura de volta com a música e os efeitos. Cada passo
 * pronto fica guardado: cancelar, fechar o app ou uma queda não perde o que já foi feito.
 */
class Dublagem(contexto: Context, private val avisar: (String, Int, Int) -> Unit) {
    private val contexto = contexto.applicationContext
    private val catalogo = CatalogoDaDublagem.obter(this.contexto)
    private val modelos = ModelosDaDublagem(this.contexto, catalogo)
    private val relogio = RelogioDaDublagem(this.contexto, catalogo, avisar)

    /** [falas] é o texto traduzido, nos tempos do arquivo. */
    class Pronta(val arquivo: File, val nota: String, val falas: List<FalaDublada> = emptyList())

    /** O que já ficou pronto deste vídeo, num JSON trocado de uma vez só. */
    private class Trabalho(val pasta: File) {
        val audio = File(pasta, "audio.wav")
        val voz = File(pasta, "voz.wav")
        private val arquivo = File(pasta, "trabalho.json")
        var falas: List<FalaDublada> = emptyList()
        var volumes = DoubleArray(0)
        var elencoJson = ""
        var textos = arrayOfNulls<String>(0)
        var tomadas = DoubleArray(0)
        /** Quantas vezes cada fala imitada já tentou, a melhor nota e a duração das que esperam ser ouvidas. */
        var tentativas = DoubleArray(0)
        var notas = DoubleArray(0)
        /** Clareza e semelhança com a pessoa, juntas: decide qual tomada fica. */
        var escolhas = DoubleArray(0)
        var esperando = DoubleArray(0)
        /** Duração natural das que esperam sobre a da voz original. */
        var razoes = DoubleArray(0)
        /** As frases traduzidas. Com elas, [falas] já são as partes que as vozes dizem. */
        var legendas: List<FalaDublada>? = null
        val elenco by lazy { RegrasDaDublagem.elenco(elencoJson) }

        init {
            pasta.mkdirs()
            pasta.setLastModified(System.currentTimeMillis())
            runCatching {
                val o = JSONObject(arquivo.readText())
                fun numeros(nome: String) = o.optJSONArray(nome)?.let { a -> DoubleArray(a.length()) { a.getDouble(it) } } ?: DoubleArray(0)
                falas = FalaDublada.ler(o.getJSONArray("falas"))
                legendas = o.optJSONArray("legendas")?.let(FalaDublada::ler)
                volumes = numeros("volumes")
                elencoJson = o.optString("elenco")
                textos = o.optJSONArray("textos")?.let { a -> Array(a.length()) { if (a.isNull(it)) null else a.getString(it) } } ?: arrayOfNulls(0)
                tomadas = numeros("tomadas")
                tentativas = numeros("tentativas")
                notas = numeros("notas")
                escolhas = numeros("escolhas").takeIf { it.size == notas.size } ?: notas.copyOf()
                esperando = numeros("esperando")
                razoes = numeros("razoes")
            }.onFailure { falas = emptyList(); elencoJson = ""; legendas = null }
        }

        fun tomada(i: Int) = File(pasta, "tomada-$i.f32")
        fun nova(i: Int) = File(pasta, "nova-$i.f32")
        fun salvar() {
            val o = JSONObject().put("falas", FalaDublada.lista(falas)).put("legendas", legendas?.let(FalaDublada::lista)).put("elenco", elencoJson)
                .put("volumes", JSONArray(volumes.toList())).put("tomadas", JSONArray(tomadas.toList()))
                .put("tentativas", JSONArray(tentativas.toList())).put("notas", JSONArray(notas.toList())).put("escolhas", JSONArray(escolhas.toList())).put("esperando", JSONArray(esperando.toList())).put("razoes", JSONArray(razoes.toList()))
                .put("textos", JSONArray().apply { textos.forEach { put(it ?: JSONObject.NULL) } })
            val novo = File(pasta, "trabalho.json.parcial")
            novo.writeText(o.toString())
            check(novo.renameTo(arquivo)) { "Não foi possível guardar o andamento da dublagem." }
        }
    }

    suspend fun noConversor(entrada: Entrada, opcoes: Opcoes): Resultado = Ffmpeg.comCopia(contexto, entrada) { copia ->
        val o = OpcoesDaDublagem.ler(opcoes.dublagem, catalogo)
        val pronta = criar(copia, entrada.uri, o, opcoes.formato)
        withContext(Dispatchers.IO) {
            Saida.gravarArquivo(contexto, Saida.nomeDeSaida(entrada.nome, "dublado-${o.idioma}", opcoes.formato), Mimes.de(opcoes.formato), pronta.arquivo)
        }.copy(nota = pronta.nota)
    }

    /** Dubla [video], uma cópia local; [original] serve para achar a legenda salva no Player. */
    suspend fun criar(video: File, original: Uri, opcoes: OpcoesDaDublagem, formato: String): Pronta {
        if (!CatalogoDaDublagem.suportado(contexto)) throw ErroDeConversao("A dublagem precisa de um celular com processador ARM de 64 bits.")
        CapacidadeDoAparelho.exigir(contexto, catalogo.modelo(opcoes.modelo))
        relogio.planejar("espera", 0.5)
        relogio.comecar("espera")
        relogio.relatar(0.0, "Esperando outra dublagem terminar")
        return umaPorVez.withLock { withContext(Dispatchers.Default) { executar(video, original, opcoes, formato) } }
    }

    private suspend fun executar(video: File, original: Uri, opcoes: OpcoesDaDublagem, formato: String): Pronta {
        val modelo = catalogo.modelo(opcoes.modelo)
        val sondagem = Ffmpeg.sondar(contexto, video)
        val soAudio = formato in SO_AUDIO
        if (!sondagem.temAudio) throw ErroDeConversao("Este arquivo não tem som para dublar.")
        if (!sondagem.temVideo && !soAudio) throw ErroDeConversao("Este arquivo só tem áudio. Escolha M4A, MP3 ou WAV na saída.")
        val segundos = sondagem.duracaoSegundos ?: 0.0
        if (segundos > LIMITE) throw ErroDeConversao("No celular, a dublagem aceita até 30 minutos. Para arquivos maiores, use o aplicativo do Windows.")

        val salvas = LegendasSalvas.falasOriginais(contexto, original)?.map { FalaDublada(it.inicio / 1e6, it.fim / 1e6, it.texto) }?.takeIf { it.isNotEmpty() }
        val trabalhos = File(contexto.filesDir, "dublagem/trabalhos").apply { mkdirs() }
        trabalhos.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > VALIDADE }?.forEach { it.deleteRecursively() }
        val chave = withContext(Dispatchers.IO) {
            LegendaAutomatica.impressao(video.length(), "dublagem-6:${modelo.id}:${opcoes.pessoas}:${resumo(salvas)}", "${opcoes.origem}>${opcoes.idioma}") { video.inputStream() }
        }
        val t = Trabalho(File(trabalhos, chave))
        val chaves = catalogo.chavesDe(modelo, opcoes.idioma, escutar = salvas == null || modelo.clona)
        relogio.planejar("modelos", modelos.falta(chaves) / 6e6)
        relogio.planejar("separacao", if (t.voz.exists()) 0.5 else segundos * relogio.ritmo("separacao") + 5)
        relogio.planejar("escuta", if (t.falas.isEmpty() && salvas == null) segundos * 0.6 * relogio.ritmo("escuta") + 5 else 0.5)
        relogio.planejar("traducao", segundos * 0.15 * relogio.ritmo("traducao") + 8)
        relogio.planejar("vozes", segundos * 0.6 * relogio.ritmo(modelo.id) + 5)
        relogio.planejar("mistura", segundos * relogio.ritmo("mistura") + 2)

        relogio.comecar("modelos")
        relogio.relatar(0.0, "Conferindo os modelos da dublagem")
        modelos.garantir(chaves) { feito, total ->
            relogio.relatar(feito.toDouble() / total, traduz("Baixando os modelos, só na primeira vez ({0} de {1} MB)", feito / 1_000_000, total / 1_000_000))
        }
        separar(t, video, segundos)
        entender(t, opcoes, salvas)
        descobrirPessoas(t, opcoes, modelo)
        relogio.planejar("traducao", t.textos.count { it == null } * relogio.ritmo("traducao") + 3)
        relogio.planejar("vozes", t.falas.sumOf { it.segundos } * relogio.ritmo(modelo.id) + 3)
        if (t.legendas == null) {
            traduzir(t, opcoes)
            // Daqui em diante cada parte da voz original tem a sua tomada.
            val partes = RegrasDaDublagem.partes(t.falas, t.textos, t.volumes, t.elencoJson)
            t.falas = partes.falas
            t.textos = partes.textos.toTypedArray()
            t.volumes = partes.volumes
            t.elencoJson = partes.elenco
            t.tomadas = DoubleArray(t.falas.size)
            t.legendas = partes.legendas
            t.salvar()
        }
        falar(t, opcoes, modelo)
        val saida = terminar(t, video, opcoes, formato, soAudio, segundos)
        val ditas = t.legendas.orEmpty()
        val originais = RegrasDaDublagem.semVoz(t.falas, t.textos, t.tomadas).size
        val nota = traduz("{0} fala(s) · {1} voz(es) · {2} · vozes criadas por IA", ditas.size, t.elenco.pessoas.size, modelo.tecnico) +
            if (originais > 0) " · " + traduz("{0} trecho(s) ficaram com a voz original", originais) else ""
        t.pasta.deleteRecursively()
        return Pronta(saida, nota, ditas)
    }

    private fun resumo(falas: List<FalaDublada>?) = if (falas == null) "asr"
        else MessageDigest.getInstance("SHA-256").digest(falas.joinToString("\n") { "${it.inicio} ${it.fim} ${it.texto}" }.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

    private suspend fun ffmpeg(vararg argumentos: String) = Ffmpeg.executar(contexto, listOf("-hide_banner", "-nostdin", "-y") + argumentos, null)

    private suspend fun separar(t: Trabalho, video: File, segundos: Double) {
        if (t.voz.exists() && t.audio.exists()) return
        relogio.comecar("separacao")
        relogio.relatar(0.0, "Lendo o som do arquivo")
        // O som original, a voz e o instrumental ocupam 350 KB por segundo cada um.
        if (t.pasta.usableSpace < (segundos * 1_500_000).toLong() + (200L shl 20)) throw ErroDeConversao("Falta espaço no aparelho para dublar este arquivo.")
        val bruto = File(t.pasta, "audio.parcial.wav")
        // O som começa no zero do vídeo, mesmo quando a trilha começa depois ou tem falhas.
        ffmpeg("-i", video.absolutePath, "-vn", "-map", "0:a:0", "-af", "aresample=async=1:first_pts=0", "-ac", "2", "-ar", "$TAXA", "-c:a", "pcm_f32le", bruto.absolutePath)
        val biblioteca = BibliotecaDaMusica(contexto)
        biblioteca.garantirModelo { f -> relogio.relatar(f * 0.1, "Baixando o modelo de separação") }
        val pasta = File(t.pasta, "faixas").apply { mkdirs() }
        try {
            val faixas = biblioteca.separar(bruto, pasta, "2", TAXA) { etapa, f -> relogio.relatar(0.1 + f * 0.9, "${traduz("Separando as vozes da música e dos efeitos")} · ${traduz(etapa)}") }
            val voz = faixas.first { it.first.id == "vozes" }.second
            check(bruto.renameTo(t.audio) && voz.renameTo(t.voz)) { "Não foi possível guardar a voz separada." }
        } finally { pasta.deleteRecursively() }
        relogio.medir("separacao", segundos)
    }

    private suspend fun voz16(t: Trabalho): File = File(t.pasta, "voz16.wav").also {
        if (it.exists()) return@also
        val novo = File(t.pasta, "voz16.parcial.wav")
        ffmpeg("-i", t.voz.absolutePath, "-ac", "1", "-ar", "16000", "-c:a", "pcm_f32le", novo.absolutePath)
        check(novo.renameTo(it)) { "Não foi possível preparar a voz separada." }
    }

    private fun mono(fonte: FonteWav, taxa: Int, de: Double, ate: Double): FloatArray {
        val inicio = maxOf(0L, (de * taxa).toLong())
        val n = ((ate * taxa).toLong() - inicio).coerceIn(0L, maxOf(0L, fonte.quadros - inicio)).toInt()
        val esquerda = FloatArray(n)
        if (n == 0) return esquerda
        fonte.copiar(0, inicio, n, esquerda)
        if (fonte.canais > 1) {
            val direita = FloatArray(n)
            fonte.copiar(1, inicio, n, direita)
            for (i in 0 until n) esquerda[i] = (esquerda[i] + direita[i]) / 2
        }
        return esquerda
    }

    private suspend fun entender(t: Trabalho, opcoes: OpcoesDaDublagem, salvas: List<FalaDublada>?) {
        if (t.falas.isNotEmpty()) return
        relogio.comecar("escuta")
        relogio.relatar(0.0, "Entendendo as falas")
        FonteWav(voz16(t)).use { fonte ->
            val duracao = fonte.quadros / 16_000.0
            val partes = generateSequence(0.0) { it + 60 }.takeWhile { it < duracao }.map { RegrasDaDublagem.volume(mono(fonte, 16_000, it, it + 60)) }.toList()
            val volume = FloatArray(partes.sumOf { it.size }).also { tudo -> var em = 0; for (p in partes) { p.copyInto(tudo, em); em += p.size } }
            var falas = salvas ?: RegrasDaDublagem.trechos(volume)
            if (salvas == null && falas.isNotEmpty()) {
                val total = falas.sumOf { it.segundos }
                var feito = 0.0
                ServidorLlama.abrir(contexto, modelos.caminho("escuta"), modelos.caminho("escuta_audio")).use { motor ->
                    falas = falas.map { fala ->
                        val texto = motor.transcrever(wav(mono(fonte, 16_000, fala.inicio - FOLGA, fala.fim + FOLGA), 16_000), opcoes.origem.takeIf { it != "auto" })
                        feito += fala.segundos
                        relogio.relatar(feito / total * 0.9, "Entendendo as falas")
                        fala.copy(texto = texto.orEmpty())
                    }
                }
                relogio.medir("escuta", total)
            }
            // Os tempos recebidos são aproximados: valem os da própria voz separada.
            t.falas = RegrasDaDublagem.frases(volume, falas.filter { it.texto.isNotEmpty() }, if (salvas != null) 0.5 else FOLGA, manter = salvas != null)
        }
        if (t.falas.isEmpty()) throw ErroDeConversao("Nenhuma fala foi reconhecida neste arquivo.")
        t.salvar()
    }

    private suspend fun descobrirPessoas(t: Trabalho, opcoes: OpcoesDaDublagem, modelo: ModeloDeDublagem) {
        if (t.elencoJson.isNotEmpty()) return
        relogio.comecar("escuta", 0.9)
        relogio.relatar(0.93, "Descobrindo quem fala")
        val arquivo = voz16(t)
        val extrator = ouvinte()
        try {
            FonteWav(arquivo).use { fonte ->
                val vetores = ArrayList<FloatArray>()
                val tons = ArrayList<Pair<Double, Double>>()
                // A pergunta e a resposta podem estar na mesma frase do reconhecedor.
                val trechos = t.falas.flatMap { it.partes.ifEmpty { listOf(it) } }.takeIf { it.size <= 4000 } ?: t.falas
                for (fala in trechos) {
                    currentCoroutineContext().ensureActive()
                    val pcm = mono(fonte, 16_000, fala.inicio, fala.fim)
                    tons += RegrasDaDublagem.tom(pcm)
                    vetores += extrator.vetor(pcm)
                }
                t.volumes = DoubleArray(tons.size) { tons[it].second }
                t.elencoJson = RegrasDaDublagem.pessoas(vetores, trechos, tons.map { it.first }, opcoes.pessoas, modelo.vozesDe(opcoes.idioma))
            }
        } finally { extrator.release() }
        t.textos = arrayOfNulls(t.falas.size)
        t.tomadas = DoubleArray(t.falas.size)
        arquivo.delete()
        t.salvar()
    }

    /** O modelo que reconhece uma pessoa pela voz. */
    private fun ouvinte() = SpeakerEmbeddingExtractor(null, SpeakerEmbeddingExtractorConfig(modelos.caminho("personagens"), Processadores.paraInferencia(), false, "cpu"))

    private fun SpeakerEmbeddingExtractor.vetor(som: FloatArray): FloatArray {
        // Falas curtas demais são repetidas até meio segundo, como nos outros aplicativos.
        val pcm = if (som.size >= 8000) som else FloatArray(8000) { if (som.isEmpty()) 0f else som[it % som.size] }
        val fluxo = createStream()
        return try {
            fluxo.acceptWaveform(pcm, 16_000)
            fluxo.inputFinished()
            compute(fluxo)
        } finally { fluxo.release() }
    }

    private suspend fun traduzir(t: Trabalho, opcoes: OpcoesDaDublagem) {
        val faltam = t.falas.indices.filter { t.textos[it] == null }
        if (faltam.isEmpty()) return
        val de = 1 - faltam.size.toDouble() / t.falas.size
        relogio.comecar("traducao", de)
        relogio.relatar(de, "Traduzindo as falas")
        ServidorLlama.abrir(contexto, modelos.caminho("traducao")).use { motor ->
            suspend fun pedir(i: Int, longa: String): Triple<String, Double, Boolean>? {
                val fala = t.falas[i]
                val mensagem = JSONObject().put("role", "user").put("content", RegrasDaDublagem.pedido(opcoes.idioma, fala, longa))
                return motor.conversar(JSONObject().put("messages", JSONArray().put(mensagem)).put("temperature", 0).put("max_tokens", 400))
                    ?.let { RegrasDaDublagem.resposta(opcoes.idioma, it, fala) }
            }
            faltam.forEachIndexed { k, i ->
                val primeira = pedir(i, "")
                var texto = primeira?.first.orEmpty()
                if (texto.isBlank()) {
                    // Se nem a segunda vier no idioma certo, só esta frase fica com a voz original.
                    texto = pedir(i, "|")?.first.orEmpty()
                } else if (primeira?.third == true) {
                    // Não cabe na fala original: pede uma versão mais curta e fica com a menor.
                    val curta = pedir(i, primeira.first)
                    if (curta != null && curta.first.isNotEmpty() && curta.second < primeira.second) texto = curta.first
                }
                t.textos[i] = texto
                t.salvar()
                relogio.relatar(de + (1 - de) * (k + 1) / faltam.size, "Traduzindo as falas")
            }
        }
        if (t.textos.all { it.isNullOrBlank() }) throw ErroDeConversao("Não foi possível traduzir as falas deste arquivo.")
        relogio.medir("traducao", faltam.size.toDouble())
    }

    private suspend fun falar(t: Trabalho, opcoes: OpcoesDaDublagem, modelo: ModeloDeDublagem) {
        val faltam = t.falas.indices.filter { !t.textos[it].isNullOrBlank() &&
            (t.tomadas[it] <= 0 || modelo.clona && t.tentativas.getOrElse(it) { 0.0 } < TENTATIVAS) }
        if (faltam.isEmpty()) return
        val pendentes = faltam.sumOf { t.falas[it].segundos }
        val de = (1 - pendentes / t.falas.sumOf { it.segundos }).coerceAtLeast(0.0)
        var prontas = t.falas.size - faltam.size
        var feito = 0.0
        fun mostrar() = relogio.relatar(de + (1 - de) * feito / pendentes, traduz("Criando as vozes · fala {0} de {1}", minOf(prontas + 1, t.falas.size), t.falas.size))
        relogio.comecar("vozes", de)
        mostrar()
        FonteWav(t.voz).use { voz ->
            val fim = voz.quadros / TAXA.toDouble()
            fun encaixar(i: Int, pcm: FloatArray, taxa: Int): Encaixe {
                val fala = t.falas[i]
                val proxima = t.falas.getOrNull(i + 1)?.inicio ?: fim
                return RegrasDaDublagem.encaixar(pcm, taxa, TAXA, opcoes.idioma, t.textos[i]!!, fala.segundos, maxOf(fala.segundos, proxima - fala.inicio - 0.05), t.volumes[i],
                    if (modelo.clona) t.elenco.pessoas[t.elenco.falas[i]].f0 else 0.0)
            }
            fun concluir(i: Int) { prontas++; feito += t.falas[i].segundos; mostrar() }

            if (!modelo.clona) {
                val vozes = abrirVozes(opcoes.idioma)
                try {
                    val vigia = KokoroCallback(currentCoroutineContext())
                    for (i in faltam) {
                        val quem = t.elenco.pessoas[t.elenco.falas[i]].voz ?: 0
                        suspend fun dizer(ritmo: Double): Encaixe {
                            val som = vozes.generateWithConfigAndCallback(t.textos[i]!!,
                                GenerationConfig(silenceScale = 0.2f, speed = ritmo.toFloat(), sid = quem, numSteps = modelo.passos, extra = mapOf("lang" to opcoes.idioma)), vigia)
                            currentCoroutineContext().ensureActive()
                            return encaixar(i, som.samples, som.sampleRate)
                        }
                        var tomada = dizer(1.0)
                        // Falar mais rápido ou mais devagar soa melhor que esticar o som pronto.
                        if (tomada.pcm.isEmpty()) tomada = dizer(0.85)
                        else if (tomada.ritmo != 1.0) tomada = listOf(tomada, dizer(tomada.ritmo))
                            .filter { it.pcm.isNotEmpty() }.minBy { abs(ln(it.razao + 1e-3)) }
                        val pcm = tomada.pcm
                        if (pcm.isNotEmpty()) {
                            gravar(t.tomada(i), pcm)
                            t.tomadas[i] = pcm.size / TAXA.toDouble()
                            t.salvar()
                        }
                        concluir(i)
                    }
                } finally { vozes.release() }
            } else {
                val amostra = { i: Int ->
                    val fala = t.falas[i]
                    val tentativa = t.tentativas[i].toInt()
                    // Um trecho longo com a transcrição dele imita melhor o timbre; se não ficar claro, a tentativa seguinte usa só o som.
                    val citacao = fala.citacao?.takeIf { tentativa % 2 == 0 && tentativa < TENTATIVAS }
                    val (a, b) = fala.amostras.ifEmpty { listOf(fala.inicio to fala.fim) }.let { it[tentativa / 2 % it.size] }
                    // O timbre fica mais fiel com vários trechos da pessoa do que com um só, quase sempre curto.
                    val trechos = if (tentativa % 2 == 0 || fala.citacao != null) t.elenco.pessoas[t.elenco.falas[i]].referencia.mapNotNull(t.falas::getOrNull) else emptyList()
                    // Se a referência original falhou, tente uma fala clara da mesma pessoa já no idioma de destino.
                    val outra = if (tentativa >= TENTATIVAS && tentativa % 2 == 0)
                        referenciaClara(i, t.elenco.falas, t.tomadas, t.notas) else null
                    val pcm = if (citacao != null) mono(voz, TAXA, citacao.inicio, citacao.fim)
                        else if (outra != null) lerPcm(t.tomada(outra))
                        else if (trechos.size > 1) juntar(trechos.map { mono(voz, TAXA, it.inicio, it.fim) })
                        else mono(voz, TAXA, a, minOf(b, a + 12))
                    // Doze segundos bastam para imitar uma voz; mais que isso só gasta memória.
                    android.util.Base64.encodeToString(wav(pcm, TAXA), android.util.Base64.NO_WRAP) to citacao?.texto
                }
                // A voz original de cada pessoa, para medir o quanto uma tomada se parece com ela.
                val pessoa = { i: Int ->
                    val proprias = t.elenco.pessoas[t.elenco.falas[i]].referencia.mapNotNull(t.falas::getOrNull).ifEmpty { listOf(t.falas[i]) }
                    juntar(proprias.map { mono(voz, TAXA, it.inicio, it.fim) })
                }
                tentarAteFicarClaro(t, opcoes, modelo, faltam, amostra, pessoa, ::encaixar) { f, texto -> relogio.relatar(de + (1 - de) * f, texto) }
            }
        }
        // Uma fala que nenhuma tentativa resolveu fica com a voz original: ela não derruba a dublagem inteira.
        if (t.tomadas.none { it > 0 }) throw ErroDeConversao("Não foi possível criar as vozes deste arquivo. Tente novamente ou escolha outra qualidade.")
        relogio.medir(modelo.id, pendentes)
    }

    /** Trechos da mesma pessoa, com uma pausa curta entre eles, até doze segundos. */
    private fun juntar(partes: List<FloatArray>): FloatArray {
        val pausa = TAXA / 10
        val saida = FloatArray(minOf(partes.sumOf { it.size + pausa }, TAXA * 12))
        var em = 0
        for (p in partes) { if (em >= saida.size) break; p.copyInto(saida, em, 0, minOf(p.size, saida.size - em)); em += p.size + pausa }
        return saida
    }

    private fun lerPcm(arquivo: File): FloatArray = FloatArray((arquivo.length() / 4).toInt()).also {
        ByteBuffer.wrap(arquivo.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it)
    }

    private fun gravar(arquivo: File, pcm: FloatArray) {
        val bytes = ByteBuffer.allocate(pcm.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asFloatBuffer().put(pcm)
        arquivo.writeBytes(bytes.array())
    }

    /**
     * Vozes imitadas às vezes saem ininteligíveis ou com outro timbre: cada tomada é ouvida pelo reconhecedor e
     * comparada com a pessoa, e as ruins ganham outra chance. Um modelo por vez na memória; o que ficou pronto sobrevive a uma interrupção.
     */
    private suspend fun tentarAteFicarClaro(t: Trabalho, opcoes: OpcoesDaDublagem, modelo: ModeloDeDublagem, faltam: List<Int>, amostra: (Int) -> Pair<String, String?>, pessoa: (Int) -> FloatArray,
        encaixar: (Int, FloatArray, Int) -> Encaixe, avisar: (Double, String) -> Unit) {
        val quantas = t.falas.size
        if (t.tentativas.size != quantas) { t.tentativas = DoubleArray(quantas); t.notas = DoubleArray(quantas) { -1.0 }; t.escolhas = DoubleArray(quantas) { -1.0 }; t.esperando = DoubleArray(quantas); t.razoes = DoubleArray(quantas) }
        // Não zerar as sementes na retomada. Só as falas sem áudio ganham mais duas tentativas.
        val limites = IntArray(quantas) { limiteDeTentativas(t.tentativas[it].toInt()) }
        val pessoas = HashMap<Int, FloatArray>()
        var base = 0.0
        while (true) {
            val abertas = faltam.filter { t.tentativas[it] < TENTATIVAS || t.tomadas[it] <= 0 && t.tentativas[it] < limites[it] }
            if (abertas.isEmpty()) return
            val parte = (1 - base) * 0.65
            val gerar = abertas.filter { t.esperando[it] <= 0 }
            if (gerar.isNotEmpty()) ServidorLlama.abrir(contexto, modelos.caminho(modelo.arquivos[0]), modelos.caminho(modelo.arquivos[1])).use { motor ->
                val total = gerar.sumOf { t.falas[it].segundos }
                var feito = 0.0
                gerar.forEachIndexed { k, i ->
                    avisar(base + parte * feito / total * 0.85, if (base > 0) traduz("Refazendo as falas que não ficaram claras") else traduz("Criando as vozes · fala {0} de {1}", quantas - gerar.size + k + 1, quantas))
                    val (referencia, palavras) = amostra(i)
                    val som = motor.pedir("/tts", JSONObject().put("input", t.textos[i]).put("lang", opcoes.idioma).put("seed", 7 + t.tentativas[i].toInt())
                        // Uma voz que não para de falar não gasta minutos do celular.
                        .put("n_predict", quadrosDaVoz(t.falas[i].segundos)).put("speaker_ref_b64", referencia).putOpt("speaker_ref_text", palavras).put("response_format", "wav").toString().toByteArray())?.let(::lerWav)
                    val nova = som?.let { encaixar(i, it.first, it.second) }
                    if (nova != null && nova.pcm.isNotEmpty()) { gravar(t.nova(i), nova.pcm); t.esperando[i] = nova.pcm.size / TAXA.toDouble(); t.razoes[i] = nova.razao } else t.tentativas[i]++
                    t.salvar()
                    feito += t.falas[i].segundos
                }
            }
            val conferir = abertas.filter { t.esperando[it] > 0 }
            if (conferir.isNotEmpty()) ServidorLlama.abrir(contexto, modelos.caminho("escuta"), modelos.caminho("escuta_audio")).use { motor ->
                val extrator = ouvinte()
                try { conferir.forEachIndexed { k, i ->
                    avisar(base + parte * (0.85 + 0.15 * k / conferir.size), traduz("Conferindo se as vozes ficaram claras"))
                    val pcm = lerPcm(t.nova(i))
                    val original = pessoas.getOrPut(t.elenco.falas[i]) { extrator.vetor(RegrasDaDublagem.voz(pessoa(i), TAXA)) }
                    val semelhanca = RegrasDaDublagem.semelhanca(original, extrator.vetor(RegrasDaDublagem.voz(pcm, TAXA)))
                    val (nota, clara, escolha) = RegrasDaDublagem.conferir(t.textos[i]!!, motor.transcrever(wav(pcm, TAXA), opcoes.idioma).orEmpty(), t.razoes[i], opcoes.idioma,
                        semelhanca, t.tentativas[i].toInt())
                    if (escolha > t.escolhas[i]) {
                        t.tomada(i).delete()
                        check(t.nova(i).renameTo(t.tomada(i))) { "Não foi possível guardar a fala dublada." }
                        t.tomadas[i] = t.esperando[i]
                        t.notas[i] = nota
                        t.escolhas[i] = escolha
                    }
                    t.esperando[i] = 0.0
                    t.tentativas[i] = if (clara) TENTATIVAS.toDouble() else t.tentativas[i] + 1
                    t.salvar()
                } } finally { extrator.release() }
            }
            base += parte
        }
    }

    /** Supertonic 3 em cinco idiomas; em chinês, o Kokoro que já vem no aplicativo. */
    private suspend fun abrirVozes(idioma: String): OfflineTts {
        val threads = Processadores.paraInferencia()
        if (idioma != "zh") return OfflineTts(config = OfflineTtsConfig(model = OfflineTtsModelConfig(numThreads = threads, provider = "cpu",
            supertonic = OfflineTtsSupertonicModelConfig(
                modelos.caminho("supertonic_duration_predictor"), modelos.caminho("supertonic_text_encoder"), modelos.caminho("supertonic_vector_estimator"),
                modelos.caminho("supertonic_vocoder"), modelos.caminho("supertonic_tts"), modelos.caminho("supertonic_unicode_indexer"), modelos.caminho("supertonic_voice"))),
            maxNumSentences = 1))
        val kokoro = withContext(Dispatchers.IO) { Kokoro.preparar(contexto) }
        return OfflineTts(config = OfflineTtsConfig(model = OfflineTtsModelConfig(numThreads = threads, provider = "cpu",
            kokoro = OfflineTtsKokoroModelConfig(
                model = File(kokoro, "model.onnx").absolutePath, voices = File(kokoro, "voices.bin").absolutePath, tokens = File(kokoro, "tokens.txt").absolutePath,
                dataDir = File(kokoro, "espeak-ng-data").absolutePath, lexicon = "${modelos.caminho("kokoro_lexicon_us_en")},${modelos.caminho("kokoro_lexicon_zh")}")),
            ruleFsts = listOf("kokoro_phone_zh", "kokoro_date_zh", "kokoro_number_zh").joinToString(",", transform = modelos::caminho), maxNumSentences = 1))
    }

    private suspend fun terminar(t: Trabalho, video: File, opcoes: OpcoesDaDublagem, formato: String, soAudio: Boolean, segundos: Double): File {
        relogio.comecar("mistura")
        val mistura = File(t.pasta, "dublado.wav")
        misturar(t, opcoes.fundo / 100.0, mistura) { relogio.relatar(it * 0.6, "Misturando as vozes com a música e os efeitos") }
        relogio.relatar(0.6, "Gravando o arquivo dublado")
        val iso = mapOf("pt" to "por", "en" to "eng", "es" to "spa", "zh" to "zho", "hi" to "hin", "ar" to "ara").getValue(opcoes.idioma)
        val rotulo = catalogo.idiomas.first { it.first == opcoes.idioma }.second
        val (codec, taxa) = when (formato) { "webm" -> "libopus" to "160k"; "mp3" -> "libmp3lame" to "224k"; "wav" -> "pcm_s16le" to ""; else -> "aac" to "224k" }
        val argumentos = mutableListOf("-hide_banner", "-nostdin", "-y", "-i", video.absolutePath, "-i", mistura.absolutePath)
        val bitrate = if (taxa.isEmpty()) emptyList() else listOf("-b:a", taxa)
        if (soAudio) argumentos += listOf("-map", "1:a:0", "-vn", "-c:a", codec) + bitrate
        else {
            val legenda = File(t.pasta, "traducao.srt")
            if (opcoes.legenda) {
                val falas = t.legendas.orEmpty().map { Fala((it.inicio * 1e6).toLong(), (it.fim * 1e6).toLong(), it.texto) }
                legenda.writeText(FerramentasDeTexto().escreverLegendas(falas, FerramentasDeTexto.SRT) ?: throw ErroDeConversao("Não foi possível gravar a legenda da tradução."))
                argumentos += listOf("-i", legenda.absolutePath)
            }
            argumentos += listOf("-map", "0:v:0", "-map", "1:a:0")
            if (opcoes.manterOriginal) argumentos += listOf("-map", "0:a:0")
            if (opcoes.legenda) argumentos += listOf("-map", "2:s:0", "-c:s", when (formato) { "webm" -> "webvtt"; "mkv" -> "srt"; else -> "mov_text" }, "-metadata:s:s:0", "language=$iso")
            argumentos += listOf("-c:v", "copy", "-c:a", codec) + bitrate + listOf("-metadata:s:a:0", "language=$iso", "-metadata:s:a:0", "title=$rotulo (dublagem por IA)", "-disposition:a:0", "default")
            if (opcoes.manterOriginal) argumentos += listOf("-metadata:s:a:1", "title=Original", "-disposition:a:1", "0")
        }
        // Quem recebe o arquivo consegue saber que as vozes são sintéticas.
        argumentos += listOf("-map_metadata", "0", "-metadata", "comment=Dublagem criada por IA com o Smells Like Tech Converter")
        if (formato in setOf("mp4", "mov", "m4a")) argumentos += listOf("-movflags", "+faststart")
        val saida = Saida.temporario(contexto, formato)
        try {
            Ffmpeg.executar(contexto, argumentos + saida.absolutePath, segundos) { relogio.relatar(0.6 + it / 100.0 * 0.4, "Gravando o arquivo dublado") }
        } catch (erro: ErroDeConversao) {
            saida.delete()
            throw if (formato == "mkv" || soAudio) erro else ErroDeConversao("Não foi possível gravar a dublagem em ${formato.uppercase()}. Tente a saída MKV, que aceita qualquer vídeo. ${erro.message}", erro)
        } catch (erro: Throwable) { saida.delete(); throw erro }
        relogio.medir("mistura", segundos)
        return saida
    }

    /** A voz separada fica fora da trilha dublada inclusive nas pausas; só volta nas falas que nenhuma voz conseguiu dizer. */
    private suspend fun misturar(t: Trabalho, fundo: Double, destino: File, andamento: (Double) -> Unit) {
        class Nova(val i: Int, val inicio: Long, val quadros: Long)
        val novas = t.falas.mapIndexed { i, f -> Nova(i, (f.inicio * TAXA).toLong(), (t.tomadas[i] * TAXA).roundToLong()) }.filter { it.quadros > 0 }
        val originais = RegrasDaDublagem.semVoz(t.falas, t.textos, t.tomadas).map { t.falas[it].inicio to t.falas[it].fim }
        val bloco = TAXA * 5
        val a = FloatArray(bloco)
        val v = FloatArray(bloco)
        FonteWav(t.audio).use { audio -> FonteWav(t.voz).use { voz -> EscritorDeWav(destino, 2, TAXA).use { saida ->
            var em = 0L
            while (em < audio.quadros) {
                currentCoroutineContext().ensureActive()
                val n = minOf(bloco.toLong(), audio.quadros - em).toInt()
                val dados = FloatArray(n * 5)
                for (c in 0..1) {
                    audio.copiar(c, em, n, a)
                    voz.copiar(c, em, n, v)
                    for (i in 0 until n) { dados[i * 2 + c] = a[i] - v[i]; dados[n * 2 + i * 2 + c] = v[i] }
                }
                for (nova in novas) {
                    if (nova.inicio >= em + n || nova.inicio + nova.quadros <= em) continue
                    val pular = maxOf(0L, em - nova.inicio)
                    val para = maxOf(0L, nova.inicio - em).toInt()
                    val quantos = minOf(nova.quadros - pular, (n - para).toLong()).toInt()
                    val bytes = ByteArray(quantos * 4)
                    RandomAccessFile(t.tomada(nova.i), "r").use { it.seek(pular * 4); it.readFully(bytes) }
                    val pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                    for (i in 0 until quantos) dados[n * 4 + para + i] += pcm.get(i)
                }
                val perto = originais.filter { (de, ate) -> ate > em / TAXA.toDouble() - 1 && de < (em + n) / TAXA.toDouble() + 1 }
                saida.escrever(RegrasDaDublagem.misturar(dados, TAXA, em, perto, fundo), n)
                em += n
                andamento(em.toDouble() / audio.quadros)
            }
        } } }
    }

    companion object {
        const val TAXA = 44_100
        private const val LIMITE = 30 * 60
        private const val FOLGA = 0.2
        /** Quantas vezes uma voz imitada pode tentar a mesma fala até ficar clara. */
        private const val TENTATIVAS = 4
        /** Limite da fala criada, em quadros de 80 ms: folga de sobra para uma voz lenta. */
        internal fun quadrosDaVoz(segundos: Double) = ((segundos * 2.5 + 3) * 12.5).toInt().coerceIn(50, 320)
        internal fun limiteDeTentativas(feitas: Int) = maxOf(TENTATIVAS, feitas - feitas % 2) + 2

        internal fun referenciaClara(i: Int, pessoas: List<Int>, duracoes: DoubleArray, notas: DoubleArray): Int? =
            pessoas.indices.filter { it != i && pessoas[it] == pessoas[i] && duracoes[it] in 1.0..12.0 && notas[it] >= 0.75 }
                .maxByOrNull { duracoes[it] }
        private const val VALIDADE = 7L * 24 * 3600 * 1000
        private val SO_AUDIO = setOf("m4a", "mp3", "wav")
        private val umaPorVez = Mutex()

        /** WAV mono de 16 bits, o formato que o motor lê. */
        internal fun wav(pcm: FloatArray, taxa: Int): ByteArray = ByteBuffer.allocate(44 + pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + pcm.size * 2); put("WAVEfmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(taxa); putInt(taxa * 2); putShort(2); putShort(16); put("data".toByteArray()); putInt(pcm.size * 2)
            for (x in pcm) putShort((x.coerceIn(-1f, 1f) * 32767).roundToInt().toShort())
        }.array()

        internal fun lerWav(wav: ByteArray): Pair<FloatArray, Int>? {
            if (wav.size < 44 || String(wav, 0, 4, Charsets.US_ASCII) != "RIFF") return null
            val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
            var taxa = 0; var bits = 0; var canais = 1; var tipo = 1; var em = 12
            while (em + 8 <= wav.size) {
                val tamanho = b.getInt(em + 4).toLong() and 0xffffffffL
                when (String(wav, em, 4, Charsets.US_ASCII)) {
                    "fmt " -> { tipo = b.getShort(em + 8).toInt() and 0xffff; canais = b.getShort(em + 10).toInt(); taxa = b.getInt(em + 12); bits = b.getShort(em + 22).toInt() }
                    "data" -> {
                        val n = minOf(tamanho, (wav.size - em - 8).toLong()).toInt()
                        if (canais != 1 || taxa <= 0) return null
                        return when {
                            bits == 32 && (tipo == 3 || tipo == 0xfffe) -> FloatArray(n / 4) { b.getFloat(em + 8 + it * 4) } to taxa
                            bits == 16 -> FloatArray(n / 2) { b.getShort(em + 8 + it * 2) / 32768f } to taxa
                            else -> null
                        }
                    }
                }
                em += 8 + (tamanho + (tamanho and 1)).coerceAtMost(wav.size.toLong()).toInt()
            }
            return null
        }
    }
}
