package br.com.smellsliketech.converter.musica

import android.content.Context
import br.com.smellsliketech.converter.conversao.ffmpeg.Ffmpeg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlin.math.pow
import br.com.smellsliketech.converter.cloudsync.ServicoDeCloudSync

data class ResumoDoProjeto(val id: String, val titulo: String, val faixas: Int, val atualizado: Long)

data class Exportado(val arquivo: File, val medidas: Medidas?, val ganhoDb: Double?)

/**
 * Os projetos musicais do Android: filesDir/musica/<id>/projeto.json e midias/<id>.wav (float32
 * na taxa do projeto). O projeto é gravado num temporário e trocado de uma vez; a mídia
 * importada nunca é alterada. Importar, exportar e separar passam pelo FFmpeg do próprio app e
 * pelo núcleo comum (Musica, MisturadorDaMusica, MasterDaMusica, SeparacaoDaMusica).
 */
class BibliotecaDaMusica(private val contexto: Context) {
    val raiz = File(contexto.filesDir, "musica")
    private val temporaria get() = File(contexto.cacheDir, "musica").apply { mkdirs() }
    val modelo = File(contexto.filesDir, "modelos/${SeparacaoDaMusica.ARQUIVO}")
    private fun arquivoDoModelo(roformer: Boolean) = if (roformer) File(modelo.parentFile, RoFormer.ARQUIVO) else modelo
    private fun tamanhoDoModelo(roformer: Boolean) = if (roformer) RoFormer.BYTES else SeparacaoDaMusica.BYTES
    private fun hashDoModelo(roformer: Boolean) = if (roformer) RoFormer.SHA256 else SeparacaoDaMusica.SHA256
    private val travaDaTransformacao = Mutex()
    private companion object { val travaDoModelo = Mutex() }

    suspend fun restaurarFaixa(entrada: File, saida: File, taxa: Int, instrumento: String, intensidade: Int) = withContext(Dispatchers.IO) {
        val perfil = when (instrumento) { "vozes", "voz_principal", "backing_vocal" -> 0; "bateria" -> 1; "baixo" -> 2; else -> 3 }
        val temp = File.createTempFile("stem-", ".wav", temporaria)
        val e = FloatArray(65536)
        val d = FloatArray(e.size)
        val diretoE = NucleoNativo.plano(e.size)
        val diretoD = NucleoNativo.plano(d.size)
        val canais = listOf(e, d)
        try {
            NucleoNativo.Restaurador(taxa, perfil, intensidade.toFloat()).use { rest ->
                FonteWav(entrada).use { fonte ->
                    EscritorDeWav(temp, 2, taxa).use { escritor ->
                        var inicio = 0L
                        while (inicio < fonte.quadros) {
                            coroutineContext.ensureActive()
                            val n = minOf(e.size.toLong(), fonte.quadros - inicio).toInt()
                            fonte.copiar(0, inicio, n, e)
                            fonte.copiar(1, inicio, n, d)
                            diretoE.asFloatBuffer().put(e, 0, n)
                            diretoD.asFloatBuffer().put(d, 0, n)
                            rest.processar(n, diretoE, diretoD)
                            diretoE.asFloatBuffer().get(e, 0, n)
                            diretoD.asFloatBuffer().get(d, 0, n)
                            escritor.escreverCanais(canais, n)
                            inicio += n
                        }
                    }
                }
                val ganho = rest.ganho()
                FonteWav(temp).use { fonte ->
                    EscritorDeWav(saida, 2, taxa).use { escritor ->
                        var inicio = 0L
                        while (inicio < fonte.quadros) {
                            coroutineContext.ensureActive()
                            val n = minOf(e.size.toLong(), fonte.quadros - inicio).toInt()
                            fonte.copiar(0, inicio, n, e)
                            fonte.copiar(1, inicio, n, d)
                            for (j in 0 until n) { e[j] *= ganho; d[j] *= ganho }
                            escritor.escreverCanais(canais, n)
                            inicio += n
                        }
                    }
                }
            }
        } catch (e: Exception) {
            saida.delete()
            throw e
        } finally {
            temp.delete()
        }
    }

    fun pasta(id: String) = File(raiz, id)
    fun midia(projeto: String, midia: String) = File(pasta(projeto), "midias/$midia.wav")

    fun listar(): List<ResumoDoProjeto> = raiz.listFiles { f -> f.isDirectory }.orEmpty().mapNotNull { dir ->
        runCatching {
            val p = ler(dir.name)
            ResumoDoProjeto(p.id, p.titulo, p.faixas.size, File(dir, "projeto.json").lastModified())
        }.getOrNull()
    }.sortedByDescending { it.atualizado }

    fun ler(id: String): ProjetoMusical {
        val arquivo = File(pasta(id), "projeto.json").takeIf { it.exists() } ?: File(pasta(id), "projeto.json.tmp")
        return ProjetoMusical.deTexto(arquivo.readText())
    }

    @Synchronized
    fun salvar(p: ProjetoMusical) {
        val dir = pasta(p.id).apply { File(this, "midias").mkdirs() }
        val temp = File(dir, "projeto.json.tmp")
        temp.writeText(p.paraJson().toString())
        check(temp.renameTo(File(dir, "projeto.json")) || run { File(dir, "projeto.json").delete(); temp.renameTo(File(dir, "projeto.json")) }) { "Não foi possível salvar o projeto." }
        ServicoDeCloudSync.aoSalvarProjeto(contexto)
    }

    fun apagar(id: String) { pasta(id).deleteRecursively() }

    /** WAVs que o projeto não conhece: tomadas de uma gravação interrompida. */
    fun soltas(p: ProjetoMusical): List<MidiaMusical> {
        val conhecidas = p.midias.map { it.id }.toSet()
        return File(pasta(p.id), "midias").listFiles { f -> f.name.endsWith(".wav") }.orEmpty()
            .filter { it.nameWithoutExtension !in conhecidas && it.length() > 44 }
            .mapNotNull { f -> runCatching { FonteWav(f).use { MidiaMusical(f.nameWithoutExtension, f.name, "wav", p.taxa, it.canais, it.quadros) } }.getOrNull() }
    }

    private suspend fun ffmpeg(argumentos: List<String>) = Ffmpeg.executar(contexto, listOf("-hide_banner", "-nostdin", "-y") + argumentos, null)

    private suspend fun transformarArquivo(origem: File, destino: File, taxa: Int, fonte: FonteDeAudio, velocidade: Double, semitons: Double, preservarTom: Boolean) = travaDaTransformacao.withLock {
        val quadros = Musica.arredondar(fonte.quadros / velocidade)
        require(quadros <= Int.MAX_VALUE.toLong() / (4L * fonte.canais)) { "A transformação gera um arquivo grande demais. Aumente a velocidade ou use uma mídia mais curta." }
        val filtro = TransformacaoDaMusica.filtroEmFluxo(taxa, fonte.quadros, velocidade, semitons, preservarTom)
        ffmpeg(listOf("-loglevel", "error", "-progress", "pipe:1", "-i", origem.absolutePath,
            "-map", "0:a:0", "-af", filtro, "-c:a", "pcm_f32le", destino.absolutePath))
    }

    /** A fonte transformada fica em disco, com a mesma duração em quadros usada no mixer. */
    internal suspend fun prepararClipe(p: ProjetoMusical, clipe: ClipeMusical): FonteWav {
        var fontePronta: FonteWav? = null
        try {
            return withContext(Dispatchers.IO) {
                val origem = midia(p.id, clipe.midia)
                val destino = File.createTempFile("tempo-tom-", ".wav", temporaria)
                try {
                    FonteWav(origem).use { fonte ->
                        transformarArquivo(origem, destino, p.taxa, fonte, clipe.velocidade ?: 1.0, clipe.semitons ?: 0.0, clipe.preservarTom ?: true)
                    }
                    coroutineContext.ensureActive()
                    FonteWav(destino, apagarAoFechar = true).also { fontePronta = it }
                } finally {
                    if (fontePronta == null) destino.delete()
                }
            }
        } catch (erro: Throwable) {
            // A troca de dispatcher pode descartar o resultado se o ajuste mudou durante a leitura.
            fontePronta?.close()
            throw erro
        }
    }

    /** Qualquer áudio vira WAV float32 na taxa do projeto (mono continua mono). */
    suspend fun importar(entrada: File, projeto: String, midia: String, taxa: Int): Pair<Long, Int> {
        val destino = midia(projeto, midia).apply { parentFile?.mkdirs() }
        ffmpeg(listOf("-i", entrada.absolutePath, "-vn", "-af", "aformat=channel_layouts=mono|stereo", "-ar", "$taxa", "-c:a", "pcm_f32le", destino.absolutePath))
        return FonteWav(destino).use { require(it.quadros <= taxa * 7200L) { "O áudio passa de 2 horas." }; it.quadros to it.canais }
    }

    /** A mistura (com master), cada faixa ou uma faixa, no formato pedido. */
    suspend fun exportar(p: ProjetoMusical, formatoId: String, master: String, soLoop: Boolean, cadaFaixa: Boolean, cauda: Boolean, faixa: String?, pasta: File, progresso: (String, Double) -> Unit): List<Exportado> = withContext(Dispatchers.Default) {
        val formato = MasterDaMusica.FORMATOS.first { it.id == formatoId }
        val usarLoop = soLoop && p.loop.fim > p.loop.inicio
        val inicio = if (usarLoop) p.loop.inicio else 0L
        val fim = if (usarLoop) p.loop.fim else Musica.duracaoEmQuadros(p)
        require(fim > inicio) { "Não há nada para exportar: grave ou importe uma faixa primeiro." }
        val quadros = fim - inicio + if (cauda) MisturadorDaMusica.caudaEmQuadros(p) else 0L
        require(quadros <= Int.MAX_VALUE / 8L) { "A mistura é grande demais para um único arquivo. Exporte um trecho pela região do loop." }
        val titulo = nome(p.titulo)
        val alvos: List<Pair<String?, String>> = when {
            faixa != null -> p.faixas.filter { it.id == faixa }.map { it.id to "$titulo-${nome(it.nome)}" }
            cadaFaixa -> p.faixas.filter { f -> f.clipes.any { !it.mudo } }.map { it.id to "$titulo-${nome(it.nome)}" }
            else -> listOf(null to titulo)
        }
        pasta.mkdirs()
        alvos.mapIndexed { i, (id, nomeDoArquivo) ->
            coroutineContext.ensureActive()
            progresso(if (id == null) "Mixando" else "Mixando $nomeDoArquivo", i.toDouble() / alvos.size)
            val contextoDaExportacao = coroutineContext
            val verificar = { contextoDaExportacao.ensureActive() }
            val fontes = mutableMapOf<String, FonteWav>()
            val temporarios = mutableListOf<File>()
            fun temp() = File.createTempFile("exportar-", ".wav", temporaria).also { temporarios.add(it) }
            val arquivo = File(pasta, "$nomeDoArquivo.${formato.extensao}")
            try {
                val clipes = p.faixas.filter { id == null || it.id == id }.flatMap { it.clipes }.filterNot { it.mudo }
                for (midia in clipes.map { it.midia }.distinct()) {
                    verificar()
                    fontes[midia] = FonteWav(midia(p.id, midia))
                }
                val transformacoes = clipes.filter(TransformacaoDaMusica::temTransformacao).distinctBy(TransformacaoDaMusica::chaveDaFonte)
                for (clipe in transformacoes) {
                    verificar()
                    fontes[TransformacaoDaMusica.chaveDaFonte(clipe)] = prepararClipe(p, clipe)
                }
                var mistura = temp()
                EscritorDeWav(mistura, 2, p.taxa).use { MisturadorDaMusica.renderizarEmWav(p, fontes, inicio, quadros, id, it, verificar) }
                var medidas: Medidas? = null
                var ganho: Double? = null
                var corte = 1.0
                if (id == null) {
                    progresso("Masterizando", (i + 0.8) / alvos.size)
                    if (p.master.velocidade != 1.0 || p.master.semitons != 0.0) {
                        val ajustada = temp()
                        FonteWav(mistura).use {
                            transformarArquivo(mistura, ajustada, p.taxa, it, p.master.velocidade, p.master.semitons, p.master.preservarTom)
                        }
                        mistura.delete()
                        mistura = ajustada
                    }
                    val preset = MasterDaMusica.PRESETS.firstOrNull { it.id == master } ?: MasterDaMusica.PRESETS[0]
                    val limitada = temp()
                    ganho = FonteWav(mistura).use { fonte ->
                        EscritorDeWav(limitada, 2, p.taxa).use { MasterDaMusica.limitar(fonte, it, p.taxa, preset, verificar) }
                    }
                    mistura.delete()
                    mistura = limitada
                    FonteWav(mistura).use { fonte ->
                        val depois = MasterDaMusica.medir(fonte, p.taxa, verificar)
                        if (depois.realDb > preset.tetoDbtp) {
                            corte = 10.0.pow((preset.tetoDbtp - depois.realDb - 0.05) / 20)
                            medidas = MasterDaMusica.medir(fonteComGanho(fonte, corte), p.taxa, verificar)
                        } else medidas = depois
                    }
                }
                progresso("Codificando", (i + 0.9) / alvos.size)
                try {
                    if (formato.extensao == "wav") {
                        FonteWav(mistura).use { fonte ->
                            arquivo.outputStream().buffered().use {
                                MasterDaMusica.escreverWav(it, fonteComGanho(fonte, corte), p.taxa, formato.bits, verificar = verificar)
                            }
                        }
                    } else {
                        val codec = when (formato.id) {
                            "flac" -> listOf("-c:a", "flac", "-sample_fmt", "s32", "-bits_per_raw_sample", "24")
                            "mp3" -> listOf("-c:a", "libmp3lame", "-b:a", "320k")
                            "aac" -> listOf("-c:a", "aac", "-b:a", "256k")
                            else -> listOf("-c:a", "libopus", "-b:a", "192k")
                        }
                        ffmpeg(listOf("-i", mistura.absolutePath, "-af", "volume=$corte") + codec + arquivo.absolutePath)
                    }
                } catch (erro: Throwable) {
                    arquivo.delete()
                    throw erro
                }
                Exportado(arquivo, medidas, ganho)
            } finally {
                fontes.values.forEach { it.close() }
                temporarios.forEach { it.delete() }
            }
        }.also { progresso("Pronto", 1.0) }
    }

    private fun fonteComGanho(fonte: FonteDeAudio, ganho: Double): FonteDeAudio {
        if (ganho == 1.0) return fonte
        return object : FonteDeAudio by fonte {
            override fun copiar(canal: Int, inicio: Long, n: Int, destino: FloatArray) {
                fonte.copiar(canal, inicio, n, destino)
                for (i in 0 until n) destino[i] = (destino[i] * ganho).toFloat()
            }
        }
    }

    private fun nome(texto: String): String {
        val limpo = java.text.Normalizer.normalize(texto, java.text.Normalizer.Form.NFD).filter { it.isLetterOrDigit() && it.code < 128 || it == ' ' || it == '-' || it == '_' }.trim().replace(' ', '-')
        return limpo.ifEmpty { "musica" }.take(60)
    }

    val modeloPronto get() = modeloPronto(false)
    fun modeloPronto(roformer: Boolean) = arquivoDoModelo(roformer).length() == tamanhoDoModelo(roformer)

    private suspend fun conferirModelo(roformer: Boolean): Boolean {
        if (!modeloPronto(roformer)) return false
        val resumo = MessageDigest.getInstance("SHA-256")
        arquivoDoModelo(roformer).inputStream().use { entrada ->
            val b = ByteArray(1 shl 16)
            while (true) {
                coroutineContext.ensureActive()
                val n = entrada.read(b)
                if (n < 0) break
                resumo.update(b, 0, n)
            }
        }
        return resumo.digest().joinToString("") { "%02x".format(it) } == hashDoModelo(roformer)
    }

    suspend fun excluirModelo(roformer: Boolean) = withContext(Dispatchers.IO) {
        travaDoModelo.withLock {
            val arquivo = arquivoDoModelo(roformer)
            check(!arquivo.exists() || arquivo.delete()) { "Não foi possível excluir o modelo baixado." }
        }
    }

    /** O Apollo do restaurador (reparo de compressão por IA), baixado e excluído como os de separação. */
    val apollo get() = File(modelo.parentFile, Apollo.ARQUIVO)
    val apolloPronto get() = apollo.length() == Apollo.BYTES

    suspend fun excluirApollo() = withContext(Dispatchers.IO) {
        travaDoModelo.withLock { check(!apollo.exists() || apollo.delete()) { "Não foi possível excluir o modelo baixado." } }
    }

    suspend fun garantirApollo(progresso: (Double) -> Unit) = withContext(Dispatchers.IO) { travaDoModelo.withLock {
        if (apolloPronto && hashDe(apollo) == Apollo.SHA256) return@withLock
        baixar(apollo, Apollo.BYTES, Apollo.SHA256, Apollo.URL, progresso)
    } }

    private suspend fun hashDe(arquivo: File): String {
        val resumo = MessageDigest.getInstance("SHA-256")
        arquivo.inputStream().use { entrada ->
            val b = ByteArray(1 shl 16)
            while (true) {
                coroutineContext.ensureActive()
                val n = entrada.read(b)
                if (n < 0) break
                resumo.update(b, 0, n)
            }
        }
        return resumo.digest().joinToString("") { "%02x".format(it) }
    }

    /** Baixa o modelo (78 MB) na primeira vez e confere o SHA-256 antes de usar. */
    suspend fun garantirModelo(roformer: Boolean = false, progresso: (Double) -> Unit) = withContext(Dispatchers.IO) { travaDoModelo.withLock {
        if (conferirModelo(roformer)) return@withLock
        baixar(arquivoDoModelo(roformer), tamanhoDoModelo(roformer), hashDoModelo(roformer),
            if (roformer) "https://converter.smellsliketech.com.br/modelos/${RoFormer.ARQUIVO}" else SeparacaoDaMusica.URL, progresso)
    } }

    private suspend fun baixar(modelo: File, bytes: Long, sha256: String, endereco: String, progresso: (Double) -> Unit) {
        modelo.parentFile?.mkdirs()
        val temp = File.createTempFile("modelo-", ".baixando", modelo.parentFile)
        val conexao = URL(endereco).openConnection() as HttpURLConnection
        conexao.connectTimeout = 20_000
        conexao.readTimeout = 60_000
        try {
            check(conexao.responseCode == 200) { "Não foi possível baixar o modelo (HTTP ${conexao.responseCode})." }
            val total = conexao.contentLengthLong.takeIf { it > 0 } ?: bytes
            val resumo = MessageDigest.getInstance("SHA-256")
            conexao.inputStream.use { entrada ->
                temp.outputStream().use { saida ->
                    val b = ByteArray(1 shl 16)
                    var recebido = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = entrada.read(b)
                        if (n < 0) break
                        recebido += n
                        check(recebido <= bytes) { "O modelo baixado é maior que o esperado." }
                        saida.write(b, 0, n)
                        resumo.update(b, 0, n)
                        progresso((recebido.toDouble() / total).coerceAtMost(1.0))
                    }
                }
            }
            val hex = resumo.digest().joinToString("") { "%02x".format(it) }
            check(hex == sha256 && temp.length() == bytes) { "O modelo baixado não confere e foi descartado." }
            check(temp.renameTo(modelo)) { "Não foi possível guardar o modelo." }
        } finally {
            conexao.disconnect()
            temp.delete()
        }
    }

    /**
     * Separa uma mídia do projeto: converte para 44,1 kHz, roda o modelo em trechos (memória
     * limitada), escreve uma faixa por WAV e volta para a taxa do projeto. Devolve os arquivos
     * na ordem do modo.
     */
    internal val manifestoRock by lazy { ManifestoRoFormer(contexto, true) }
    private val manifestoRoFormer by lazy { ManifestoRoFormer(contexto, false) }
    internal val especialistasRock by lazy { DryPaint.carregar(contexto) }

    suspend fun aplicarEfeitoAoTrecho(entrada: File, saida: File, taxa: Int, clipe: ClipeMusical,
                                    efeito: EfeitoMusical): Long = withContext(Dispatchers.IO) {
        val comprimento = maxOf(1, Musica.arredondar(clipe.duracao * (clipe.velocidade ?: 1.0)))
        val cadeia = CadeiaMusical(taxa).apply { sincronizar(listOf(efeito)) }
        val pcm = List(2) { FloatArray(8192) }
        FonteWav(entrada).use { fonte ->
            EscritorDeWav(saida, 2, taxa).use { escritor ->
                var inicio = 0L
                while (inicio < comprimento) {
                    coroutineContext.ensureActive()
                    val n = minOf(pcm[0].size.toLong(), comprimento - inicio).toInt()
                    for (c in 0..1) fonte.copiar(minOf(c, fonte.canais - 1), clipe.inicioNaMidia + inicio, n, pcm[c])
                    cadeia.processar(pcm[0], pcm[1], n)
                    escritor.escreverCanais(pcm, n)
                    inicio += n
                }
            }
        }
        comprimento
    }
    private fun localRock(nome: String): File {
        val importado = File(modelo.parentFile, nome)
        return if (importado.isFile) importado else File(contexto.getExternalFilesDir(null) ?: contexto.filesDir, nome)
    }
    private fun modeloRockLocal() = localRock(manifestoRock.arquivo)
    val rockPrecisionLocal get() = RoFormer.disponivel && modeloRockLocal().length() == manifestoRock.bytes
    internal val suportaDryPaint by lazy {
        val sistema = contexto.getSystemService(android.app.ActivityManager::class.java)
        val memoria = android.app.ActivityManager.MemoryInfo()
        sistema?.getMemoryInfo(memoria)
        memoria.totalMem >= 5L * 1024 * 1024 * 1024
    }
    internal fun temEspecialistaRock(chave: String): Boolean =
        suportaDryPaint && rockPrecisionLocal && especialistaRockInstalado(chave)

    internal fun especialistaRockInstalado(chave: String): Boolean {
        val dados = especialistasRock.getValue(chave)
        return localRock(dados.arquivo).length() == dados.bytes
    }

    internal suspend fun garantirRock(progresso: (Double) -> Unit) = withContext(Dispatchers.IO) {
        travaDoModelo.withLock {
            check(RoFormer.disponivel) { "O núcleo deste aparelho não oferece suporte ao RoFormer." }
            val instalado = modeloRockLocal()
            if (instalado.length() == manifestoRock.bytes && hashDe(instalado) == manifestoRock.sha256) return@withLock
            baixar(File(modelo.parentFile, manifestoRock.arquivo), manifestoRock.bytes, manifestoRock.sha256,
                "https://converter.smellsliketech.com.br/modelos/${manifestoRock.arquivo}", progresso)
        }
    }

    /** Baixa um modelo Dry Paint (vozes ou guitarra) do R2 e confere o SHA-256, como os demais. */
    internal suspend fun garantirEspecialistaRock(chave: String, progresso: (Double) -> Unit) = withContext(Dispatchers.IO) {
        travaDoModelo.withLock {
            check(suportaDryPaint) { "Os modelos Dry Paint deste perfil precisam de mais memória neste aparelho." }
            val dados = especialistasRock.getValue(chave)
            val instalado = localRock(dados.arquivo)
            if (instalado.length() == dados.bytes && hashDe(instalado) == dados.hash) return@withLock
            baixar(File(modelo.parentFile, dados.arquivo), dados.bytes, dados.hash,
                "https://converter.smellsliketech.com.br/modelos/${dados.arquivo}", progresso)
        }
    }

    internal suspend fun excluirRock(especialista: String? = null) = withContext(Dispatchers.IO) {
        travaDoModelo.withLock {
            val nome = especialista?.let { especialistasRock.getValue(it).arquivo } ?: manifestoRock.arquivo
            val arquivos = listOf(File(modelo.parentFile, nome), File(contexto.getExternalFilesDir(null) ?: contexto.filesDir, nome))
            arquivos.distinct().forEach { arquivo ->
                check(!arquivo.exists() || arquivo.delete()) { "Não foi possível excluir o modelo baixado." }
            }
        }
    }

    internal var prefereRockPrecision: Boolean
        get() = contexto.getSharedPreferences("criacao-musical", Context.MODE_PRIVATE).getBoolean("rock-precision", false)
        set(valor) { contexto.getSharedPreferences("criacao-musical", Context.MODE_PRIVATE).edit().putBoolean("rock-precision", valor).apply() }

    suspend fun separar(entrada: File, saida: File, modo: String, taxa: Int, refinada: Boolean = false,
                        intensidadeBateria: Int = 2, dividirVoz: Boolean = true, presenca: MutableMap<String, String>? = null,
                        dividirGuitarra: Boolean = false,
                        progresso: (String, Double) -> Unit): List<Pair<FaixaDoModo, File>> = withContext(Dispatchers.Default) {
        val rock = modo == RoFormer.ROCK
        val roformer = rock || modo == RoFormer.modo.id
        check(!rock || !dividirGuitarra || temEspecialistaRock("guitarra")) {
            if (suportaDryPaint) "Baixe o modelo de guitarra base e solo para ativar esta divisão."
            else "Os modelos Dry Paint deste perfil precisam de mais memória neste aparelho."
        }
        val manifesto = if (rock) manifestoRock else if (roformer) manifestoRoFormer else null
        check(!roformer || RoFormer.disponivel) { "O núcleo deste aparelho não oferece suporte ao RoFormer." }
        val arquivo = if (rock) modeloRockLocal() else arquivoDoModelo(roformer)
        check(withContext(Dispatchers.IO) {
            if (rock) rockPrecisionLocal && hashDe(arquivo) == manifestoRock.sha256 else conferirModelo(roformer)
        }) { "O modelo de separação está ausente ou não confere." }
        val trabalhoAtual = coroutineContext[kotlinx.coroutines.Job]
        val trabalho = File(temporaria, "separacao-${System.nanoTime()}").apply { mkdirs() }
        val gerados = mutableListOf<File>()
        try {
            progresso("Preparando o áudio", 0.0)
            val a44 = File(trabalho, "entrada.wav")
            ffmpeg(listOf("-i", entrada.absolutePath, "-ac", "2", "-ar", "44100", "-c:a", "pcm_f32le", a44.absolutePath))
            val definicao = when {
                rock -> RoFormer.modoRock(dividirVoz)
                roformer -> RoFormer.modo
                else -> SeparacaoDaMusica.modo(modo) ?: error("Modo de separação desconhecido.")
            }
            val dueto = rock && dividirVoz && temEspecialistaRock("dueto")
            val guitarra = rock && dividirGuitarra
            val etapas = listOfNotNull("dueto".takeIf { dueto }, "guitarra".takeIf { guitarra })
            val fimDaSeparacao = if (etapas.isEmpty()) 1.0 else 0.55
            // Só os núcleos rápidos: em big.LITTLE os econômicos atrasariam o modelo inteiro.
            val threads = br.com.smellsliketech.converter.conversao.Processadores.paraInferencia()
            val acelerar = br.com.smellsliketech.converter.conversao.Processadores.aceleradorLigado(contexto)
            InferenciaOnnx(arquivo.absolutePath, if (roformer) minOf(2, threads) else threads, roformer, acelerar && !roformer).use { sessao ->
                if (acelerar) progresso(if (sessao.usandoAcelerador) "Usando o acelerador de IA do aparelho" else "Acelerador recusou o modelo: usando a CPU", 0.0)
                /** Uma passada do modelo: [wav] (44,1 kHz) vira uma faixa por WAV em [pasta]. */
                suspend fun passada(wav: File, pasta: File, de: Double, peso: Double, etapa: String?) {
                    pasta.mkdirs()
                    val escritores = definicao.faixas.map { EscritorDeWav(File(pasta, "${it.id}-44k.wav"), 2, SeparacaoDaMusica.TAXA) }
                    val esquerdos = arrayOfNulls<FloatArray>(definicao.faixas.size)
                    val forma = longArrayOf(1, 2, SeparacaoDaMusica.QUADROS_POR_TRECHO.toLong(), SeparacaoDaMusica.BANDAS.toLong())
                    try {
                        FonteWav(wav).use { fonte ->
                            if (manifesto != null) RoFormer.separar(fonte, sessao, escritores, manifesto, definicao, if (rock) intensidadeBateria else 0) {
                                progresso(if (rock) "Separando com Rock Precision · CPU" else "Separando com o RoFormer", de + peso * it)
                            }
                            else SeparacaoDaMusica.separar(
                                fonte.quadros, fonte.canais,
                                { c, inicio, n, destino -> fonte.copiar(c, inicio, n, destino) },
                                { magnitude -> sessao.executar(magnitude, forma, "magnitude", "estimativas") },
                                { f, c, _, amostras, n ->
                                    val copia = amostras.copyOf(n)
                                    if (c == 0) esquerdos[f] = copia else escritores[f].escreverCanais(listOf(esquerdos[f]!!, copia), n)
                                },
                                modo,
                                progresso = { progresso(etapa ?: "Separando as faixas", de + peso * it) },
                                cancelado = { trabalhoAtual?.isActive == false },
                                nativo = contexto.getSharedPreferences("criacao-musical", Context.MODE_PRIVATE).getBoolean("motor-nativo", false),
                                refinada = refinada,
                            )
                        }
                    } finally {
                        escritores.forEach { it.close() }
                    }
                }
                passada(a44, trabalho, 0.0, fimDaSeparacao, null)
            }
            if (roformer && refinada && NucleoNativo.temRefinoDeAgudos) {
                progresso("Refinando os agudos", fimDaSeparacao)
                TratamentosDaSeparacao.refinarAgudos(definicao.faixas.map { File(trabalho, "${it.id}-44k.wav") }, SeparacaoDaMusica.TAXA)
            }
            for ((indice, chave) in etapas.withIndex()) {
                val especialista = especialistasRock.getValue(chave)
                val pesos = localRock(especialista.arquivo)
                check(pesos.length() == especialista.bytes && withContext(Dispatchers.IO) { hashDe(pesos) } == especialista.hash) {
                    "O modelo local do Dry Paint está ausente ou não confere."
                }
                val voz = chave == "dueto"
                val etapa = if (voz) "Separando as duas vozes com Dry Paint" else "Separando guitarra base e solo com Dry Paint"
                val pai = File(trabalho, if (voz) "voz_principal-44k.wav" else "guitarra-44k.wav")
                val apoio = if (voz) File(trabalho, "backing_vocal-44k.wav") else null
                val a = File(trabalho, if (voz) "principal-dry.wav" else "guitarra_solo-44k.wav")
                val b = File(trabalho, if (voz) "backing-dry.wav" else "guitarra_base-44k.wav")
                DryPaint.separar(pesos, especialista, pai, apoio, a, b) { f ->
                    progresso(etapa, fimDaSeparacao + (1 - fimDaSeparacao) * (indice + f) / etapas.size)
                }
                if (apoio != null) {
                    java.nio.file.Files.move(a.toPath(), pai.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    java.nio.file.Files.move(b.toPath(), apoio.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                }
            }
            if (rock && presenca != null) {
                FonteWav(a44).use { referencia ->
                    for (f in definicao.faixas.filter { it.id == "piano" || it.id == "backing_vocal" }) {
                        FonteWav(File(trabalho, "${f.id}-44k.wav")).use { faixa -> presenca[f.id] = presencaRock(referencia, faixa) }
                    }
                }
            }
            saida.mkdirs()
            (if (guitarra) RoFormer.modoRock(dividirVoz, true) else definicao).faixas.map { faixa ->
                progresso("Voltando ${faixa.rotulo} à taxa do projeto", 1.0)
                val destino = File(saida, "${faixa.id}-${System.nanoTime()}.wav")
                gerados.add(destino)
                ffmpeg(listOf("-i", File(trabalho, "${faixa.id}-44k.wav").absolutePath, "-ar", "$taxa", "-c:a", "pcm_f32le", destino.absolutePath))
                faixa to destino
            }
        } catch (erro: Throwable) {
            gerados.forEach { it.delete() }
            throw erro
        } finally {
            trabalho.deleteRecursively()
        }
    }

    private suspend fun presencaRock(referencia: FonteWav, faixa: FonteWav): String {
        require(referencia.quadros == faixa.quadros)
        val n = 44100 / 4
        val pcm = FloatArray(n)
        val diretos = List(4) { NucleoNativo.plano(n) }
        var i = 0L
        var estado = 0
        while (i < faixa.quadros && estado < 2) {
            coroutineContext.ensureActive()
            val quadros = minOf(n.toLong(), faixa.quadros - i).toInt()
            for (c in diretos.indices) {
                val fonte = if (c < 2) referencia else faixa
                fonte.copiar(c % 2, i, quadros, pcm)
                diretos[c].asFloatBuffer().put(pcm, 0, quadros)
            }
            estado = maxOf(estado, NucleoNativo.presencaRock(diretos[0], diretos[1], diretos[2], diretos[3], quadros))
            i += quadros
        }
        return listOf("likely_absent", "uncertain", "present")[estado]
    }

    /**
     * Restaura um arquivo de áudio (experimental): decodifica para WAV float, diagnostica, mede,
     * planeja e passa pela cadeia do v4 no núcleo nativo e grava no formato pedido. O original não muda.
     * [taxa] nula mantém a taxa do arquivo; [nivelar] iguala o volume ao do original (A/B).
     */
    suspend fun restaurarAudio(entrada: File, saida: File, opcoes: RestauradorDeAudio.Opcoes, taxa: Int? = null, nivelar: Boolean = false,
                               progresso: (String, Double) -> Unit): TratamentosDaSeparacao.Restaurado = withContext(Dispatchers.Default) {
        check(NucleoNativo.temRestaurador && NucleoNativo.temCadeia) { "O restaurador precisa do núcleo de áudio nativo 1.5." }
        val trabalho = File(temporaria, "restauracao-${System.nanoTime()}").apply { mkdirs() }
        try {
            progresso("Lendo o áudio", 0.0)
            val wav = File(trabalho, "entrada.wav")
            ffmpeg(listOf("-i", entrada.absolutePath, "-vn", "-af", "aformat=channel_layouts=mono|stereo") + (taxa?.let { listOf("-ar", "$it") } ?: emptyList()) + listOf("-c:a", "pcm_f32le", wav.absolutePath))
            val restaurado = File(trabalho, "restaurado.wav")
            val r = TratamentosDaSeparacao.restaurar(wav, restaurado, opcoes, nivelar, coroutineContext[kotlinx.coroutines.Job], progresso) { plano, limpo, avancar ->
                // Reparo de compressão por IA (Apollo), sobre o áudio já limpo, a 44,1 kHz estéreo;
                // volta à taxa e aos canais do arquivo.
                val ia = plano.ia!!
                check(Apollo.disponivel) { "O Apollo precisa de um aparelho de 64 bits." }
                if (!(apolloPronto && hashDe(apollo) == Apollo.SHA256)) garantirApollo { f -> progresso("Baixando o modelo Apollo (só na primeira vez)", f) }
                val (quadros, canais, taxaDoWav) = FonteWav(limpo).use { Triple(it.quadros, it.canais, TratamentosDaSeparacao.taxaDoWav(limpo)) }
                val a44 = File(trabalho, "apollo-entrada.wav")
                ffmpeg(listOf("-i", limpo.absolutePath, "-ac", "2", "-ar", "${Apollo.TAXA}", "-c:a", "pcm_f32le", a44.absolutePath))
                val pronto = File(trabalho, "apollo.wav")
                InferenciaOnnx(apollo.absolutePath, minOf(4, br.com.smellsliketech.converter.conversao.Processadores.paraInferencia()), economizarMemoria = true).use { sessao ->
                    FonteWav(a44).use { fonte -> EscritorDeWav(pronto, 2, Apollo.TAXA).use { escritor ->
                        Apollo.restaurar(fonte, escritor, Apollo.executor(sessao, ia.corteHz, ia.mistura), avancar)
                    } }
                }
                val deVolta = File(trabalho, "apollo-de-volta.wav")
                // apad + atrim acertam a duração exata depois da troca de taxa.
                ffmpeg(listOf("-i", pronto.absolutePath, "-ac", "$canais", "-ar", "$taxaDoWav", "-af", "apad,atrim=end_sample=$quadros", "-c:a", "pcm_f32le", deVolta.absolutePath))
                deVolta
            }
            progresso("Gravando o arquivo", 0.97)
            val codec = when (opcoes.formato) {
                "flac" -> listOf("-c:a", "flac", "-sample_fmt", "s32")
                "mp3" -> listOf("-c:a", "libmp3lame", "-b:a", "320k")
                "wav-32f" -> listOf("-c:a", "pcm_f32le")
                else -> listOf("-c:a", "pcm_s24le")
            }
            saida.parentFile?.mkdirs()
            ffmpeg(listOf("-i", restaurado.absolutePath) + codec + listOf(saida.absolutePath))
            r
        } finally {
            trabalho.deleteRecursively()
        }
    }

    /** Redução de ruído offline numa mídia: escreve um WAV novo (estéreo). */
    suspend fun reduzirRuido(entrada: File, saida: File, taxa: Int) = withContext(Dispatchers.Default) {
        FonteWav(entrada).use { fonte ->
            EscritorDeWav(saida, 2, taxa).use { escritor ->
                var esquerdo: FloatArray? = null
                SeparacaoDaMusica.reduzirRuido(fonte.quadros, fonte.canais, { c, inicio, n, d -> fonte.copiar(c, inicio, n, d) }, EmissorDeAmostras { c, _, amostras, n ->
                    if (c == 0) esquerdo = amostras.copyOf(n) else escritor.escreverCanais(listOf(esquerdo!!, amostras.copyOf(n)), n)
                })
            }
        }
    }
}
