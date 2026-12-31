package br.com.smellsliketech.converter.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteAction
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.AssetFileDescriptor
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Binder
import android.os.CancellationSignal
import android.os.Handler
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import br.com.smellsliketech.converter.MainActivity
import br.com.smellsliketech.converter.R
import br.com.smellsliketech.converter.player.ComandoDeSessao as Comando
import br.com.smellsliketech.converter.traduz
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import br.com.smellsliketech.converter.conversao.ffmpeg.Ffmpeg
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.pow

internal enum class ModoDeTonalidade(val rotulo: String) {
    MANTER("Manter tonalidade"),
    ACOMPANHAR("Acompanhar velocidade"),
    INDEPENDENTE("Independente"),
}

internal data class EstadoDoPlayer(
    val uri: Uri? = null,
    val carregando: Boolean = false,
    val bytesPreparados: Long? = null,
    /** Porcentagem da cópia que o FFmpeg prepara quando o Android recusa o arquivo. */
    val preparandoComFfmpeg: Int? = null,
    val pronto: Boolean = false,
    val tocando: Boolean = false,
    val posicao: Int = 0,
    val duracao: Int = 0,
    val proporcao: Float = 16f / 9,
    val alturaDoVideo: Int = 0,
    val velocidade: Float = 1f,
    val semitons: Float = 0f,
    val cents: Float = 0f,
    val modoDeTonalidade: ModoDeTonalidade = ModoDeTonalidade.MANTER,
    val repetir: Boolean = false,
    val inicioAb: Int? = null,
    val fimAb: Int? = null,
    val marcadores: List<Int> = emptyList(),
    val faixas: List<FaixaDeReproducao> = emptyList(),
    /** O `indice` da faixa de áudio que está tocando; −1 enquanto o motor não disse. */
    val faixaDeAudio: Int = -1,
    val fps: Int = 0,
    val tecnica: String = "",
    val terminou: Boolean = false,
    val nucleo: Boolean = false,
    val taxaPcm: Int = 0,
    val canaisDaFonte: Int = 0,
    val soAudio: Boolean = false,
    val efeitos: EfeitosDoPlayer = EfeitosDoPlayer(),
    val pico: Float = 0f,
    val rms: Float = 0f,
    val visualizar: Boolean = false,
    val espectro: FloatArray? = null,
    val formaDeOnda: List<Float> = emptyList(),
    /** Volume do Player, de 0 a 1, independente do volume do sistema. */
    val volume: Float = 1f,
    val erro: String? = null,
)

@OptIn(UnstableApi::class)
internal class ServicoDoPlayer : Service() {
    inner class Ligacao : Binder() {
        val servico get() = this@ServicoDoPlayer
    }

    private val ligacao = Ligacao()
    private val handler = Handler(Looper.getMainLooper())
    private val estadoAtual = MutableStateFlow(EstadoDoPlayer())
    val estado = estadoAtual.asStateFlow()
    val metricas = MetricasDoPlayer()
    private val escopo = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val exclusaoDaFonte = Mutex()
    private val fontes by lazy { FontesSeekableDoPlayer(this) }
    private var abertura: Job? = null
    /** Quantas vezes a reserva do FFmpeg já foi tentada para o arquivo aberto (0, 1 = copiando, 2 = recodificando). */
    private var tentativasDaReserva = 0
    private var abertoEm = 0L
    private var cancelamento: CancellationSignal? = null
    private var motor: MediaPlayer? = null
    private var nucleo: AudioDoNucleo? = null
    private var ganhoDaTag: Float? = null
    private var lendoTag: Job? = null
    private var iniciarAoPreparar = false
    private var erroAoPreparar: String? = null
    private var visor: Surface? = null
    private var arquivo: Fonte? = null
    private var primeiroPlano = false
    private var inicioPendente = false
    private var geracao = 0L
    private val transporte = TransporteDoPlayer()
    private val memoria by lazy { MemoriaDeReproducao(this) }
    private val formasDeOnda = linkedMapOf<Uri, FloatArray>()
    private var ultimoSalvamento = 0L
    private var preparadoParaRetomar = false
    private lateinit var sessao: MediaSession
    private lateinit var audio: AudioManager
    private lateinit var foco: AudioFocusRequest
    private lateinit var notificacoes: NotificationManager
    private val atributos = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val foneDesconectado = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) aoFicarRuidoso()
        }
    }

    internal val emPrimeiroPlano: Boolean get() = primeiroPlano

    internal fun aoFicarRuidoso() = pausar()

    internal fun acoesDePip(): List<RemoteAction> {
        val tocando = estadoAtual.value.tocando
        val rotuloAlternar = traduz(if (tocando) "Pausar" else "Reproduzir")
        val iconeAlternar = Icon.createWithResource(
            this,
            if (tocando) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
        )
        val alternar = RemoteAction(
            iconeAlternar,
            rotuloAlternar,
            rotuloAlternar,
            acao(if (tocando) PAUSAR else ACIONAR, if (tocando) 2 else 1),
        )
        val rotuloParar = traduz("Parar")
        val pararAcao = RemoteAction(
            Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
            rotuloParar,
            rotuloParar,
            acao(PARAR, 3),
        )
        return listOf(alternar, pararAcao)
    }
    private val retirarNotificacao = Runnable { pararPrimeiroPlano() }
    private val seekExpirado = Runnable {
        if (transporte.comando(Comando.SEEK_EXPIRADO, geracao, lerPosicao()) == 0L) {
            publicarPosicao()
            erro("Não foi possível avançar neste arquivo.")
            publicarSessao()
        }
    }
    private val relogio = object : Runnable {
        override fun run() {
            if (!estadoAtual.value.tocando) return
            atualizarPosicao()
            handler.postDelayed(this, 200)
        }
    }

    override fun onCreate() {
        super.onCreate()
        audio = getSystemService(AudioManager::class.java)
        notificacoes = getSystemService(NotificationManager::class.java)
        notificacoes.createNotificationChannel(NotificationChannel(CANAL, "SLT Player", NotificationManager.IMPORTANCE_LOW))
        foco = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(atributos)
            .setWillPauseWhenDucked(true).setOnAudioFocusChangeListener({ if (it < 0) pausar() }, handler).build()
        ContextCompat.registerReceiver(this, foneDesconectado, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        sessao = MediaSession(this, "SLT Player").apply {
            setSessionActivity(abrirTela())
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = reproduzir()
                override fun onPause() = pausar()
                override fun onSeekTo(pos: Long) = buscar(pos)
                override fun onStop() {
                    // O sistema descarta o cartão do arquivo anterior com atraso e manda parar a sessão, que já é a do novo.
                    val doSistema = sessao.currentControllerInfo.packageName == "com.android.systemui"
                    if (doSistema && android.os.SystemClock.elapsedRealtime() - abertoEm < ATRASO_DO_CARTAO_MS) return
                    parar()
                }
            }, handler)
        }
    }

    override fun onBind(intent: Intent?): IBinder = ligacao

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null && geracao > 0 && intent.getLongExtra(GERACAO, 0) == geracao) when (intent.action) {
            ACIONAR -> {
                if (!intent.getBooleanExtra(INICIO_LOCAL, false) || inicioPendente) {
                    inicioPendente = false
                    iniciarReproducao()
                }
            }
            PAUSAR -> pausar()
            PARAR -> parar()
        }
        if (!primeiroPlano) stopSelfResult(startId)
        return START_NOT_STICKY
    }

    fun abrir(fonte: Fonte, iniciar: Boolean = false, motivo: String? = null) {
        if (arquivo?.uri == fonte.uri && (motor != null || nucleo != null || abertura?.isActive == true)) return
        val superficie = visor
        val volumeAnterior = estadoAtual.value.volume
        fechar()
        visor = superficie?.takeIf { it.isValid }
        iniciarAoPreparar = iniciar
        erroAoPreparar = motivo
        metricas.iniciarAbertura()
        abertoEm = android.os.SystemClock.elapsedRealtime()
        geracao = transporte.comando(Comando.ABRIR, 0)
        if (geracao <= 0) {
            estadoAtual.value = EstadoDoPlayer(uri = fonte.uri, erro = "Não foi possível iniciar a sessão do Player.")
            return
        }
        arquivo = fonte
        tentativasDaReserva = 0
        estadoAtual.value = EstadoDoPlayer(uri = fonte.uri, carregando = true, volume = volumeAnterior)
        val atual = geracao
        val sinal = CancellationSignal()
        cancelamento = sinal
        abertura = escopo.launch {
            try {
                exclusaoDaFonte.withLock {
                    fontes.abrir(fonte.uri, sinal, { bytes ->
                        if (atual == geracao) estadoAtual.value = estadoAtual.value.copy(bytesPreparados = bytes)
                    }) { descritor ->
                        if (atual == geracao) prepararMotor(fonte, descritor)
                    }
                }
            } catch (erro: CancellationException) {
                throw erro
            } catch (_: LimiteDaFonteDoPlayer) {
                if (atual == geracao) falhar("A fonte precisa caber em uma cópia temporária de até 512 MiB.")
            } catch (_: Exception) {
                if (atual == geracao) falhar("Não foi possível abrir o arquivo.")
            } finally {
                if (cancelamento === sinal) cancelamento = null
            }
        }
    }

    private fun prepararMotor(fonte: Fonte, descritor: AssetFileDescriptor) {
        val novo = MediaPlayer()
        motor = novo
        novo.setAudioAttributes(atributos)
        novo.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
        novo.setOnPreparedListener {
            if (motor !== it) return@setOnPreparedListener
            metricas.concluirAbertura()
            metricas.atualizar(0, 0, Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory())
            val duracao = it.duration
            if (transporte.comando(Comando.PRONTO, geracao, if (duracao < 0) -1L else duracao.toLong() * 1000) != 0L) return@setOnPreparedListener
            val faixas = runCatching { it.trackInfo.mapIndexed { indice, trilha ->
                FaixaDeReproducao(indice, trilha.trackType, trilha.language, trilha.format?.getString(android.media.MediaFormat.KEY_MIME))
            } }.getOrDefault(emptyList())
            val metadados = runCatching { it.metrics }.getOrNull()
            val largura = it.videoWidth
            val altura = it.videoHeight
            val mime = faixas.mapNotNull(FaixaDeReproducao::codec).distinct()
            val fps = faixas.firstOrNull { faixa -> faixa.tipo == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO }?.let { faixa ->
                runCatching { it.trackInfo[faixa.indice].format?.getInteger(android.media.MediaFormat.KEY_FRAME_RATE) }.getOrNull()
            } ?: 0
            val codecs = listOfNotNull(
                metadados?.getString(MediaPlayer.MetricsConstants.MIME_TYPE_VIDEO),
                metadados?.getString(MediaPlayer.MetricsConstants.MIME_TYPE_AUDIO),
            ).distinct().ifEmpty { mime }
            estadoAtual.value = estadoAtual.value.copy(carregando = false, bytesPreparados = null, pronto = true,
                duracao = duracao.coerceAtLeast(0), faixas = faixas, faixaDeAudio = faixaTocando(it), fps = fps, alturaDoVideo = altura, marcadores = memoria.marcadores(fonte.uri),
                tecnica = (listOfNotNull(if (largura > 0 && altura > 0) "$largura × $altura" else null) + codecs + listOfNotNull(if (fps > 0) "$fps fps" else null)).joinToString(" · "))
            val posicao = memoria.posicao(fonte.uri)
            if (posicao in 1 until duracao) buscar(posicao.toLong())
            if (iniciarAoPreparar) { iniciarAoPreparar = false; reproduzir() }
            erroAoPreparar?.let(::erro)
            erroAoPreparar = null
            sessao.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, fonte.nome)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, capa)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, duracao.coerceAtLeast(0).toLong()).build())
            publicarSessao()
        }
        novo.setOnVideoSizeChangedListener { media, w, h ->
            if (motor === media && w > 0 && h > 0) estadoAtual.value = estadoAtual.value.copy(proporcao = (w.toFloat() / h).coerceIn(.3f, 5f), alturaDoVideo = h)
        }
        novo.setOnSeekCompleteListener { media ->
            if (motor === media) {
                metricas.concluirBusca()
                handler.removeCallbacks(seekExpirado)
                val proximo = transporte.comando(Comando.BUSCOU, geracao, lerPosicao())
                if (proximo >= 0) enviarSeek(media, proximo) else if (proximo == -2L) {
                    publicarPosicao()
                    guardarPosicao()
                    publicarSessao()
                }
            }
        }
        novo.setOnInfoListener { media, codigo, _ ->
            if (motor === media && estadoAtual.value.tocando) when (codigo) {
                MediaPlayer.MEDIA_INFO_BUFFERING_START -> {
                    transporte.comando(Comando.BUFFER, geracao)
                    publicarSessao()
                }
                MediaPlayer.MEDIA_INFO_BUFFERING_END -> {
                    transporte.comando(Comando.REPRODUZINDO, geracao)
                    publicarSessao()
                }
            }
            false
        }
        novo.setOnCompletionListener {
            if (motor === it && transporte.comando(Comando.FIM, geracao) == 0L) {
                handler.removeCallbacks(seekExpirado)
                val atual = estadoAtual.value
                if (atual.inicioAb != null && atual.fimAb != null) {
                    buscar(atual.inicioAb.toLong())
                    it.start()
                    transporte.comando(Comando.REPRODUZINDO, geracao)
                    return@setOnCompletionListener
                }
                publicarPosicao()
                estadoAtual.value = estadoAtual.value.copy(tocando = false, terminou = true)
                memoria.salvar(fonte.uri, posicao = 0)
                audio.abandonAudioFocusRequest(foco)
                publicarSessao()
                pararPrimeiroPlano()
            }
        }
        novo.setOnErrorListener { media, _, _ ->
            if (motor === media) {
                if (tentativasDaReserva < 2 && Ffmpeg.disponivel(this)) abrirPelaReserva(fonte)
                else falhar("Nem o Android nem o FFmpeg conseguiram decodificar esta mídia.")
            }
            true
        }
        novo.setDataSource(descritor)
        visor?.takeIf { it.isValid }?.let(novo::setSurface)
        novo.prepareAsync()
    }

    /**
     * O Android recusou o arquivo: o FFmpeg do app prepara uma cópia tocável (primeiro só
     * copiando o que o aparelho decodifica, depois recodificando) e o Player abre essa cópia.
     */
    private fun abrirPelaReserva(fonte: Fonte) {
        // Há arquivo que o Android só recusa depois de "pronto", já tocando (ProRes, por exemplo). A sessão
        // recomeça, senão recusaria a cópia do FFmpeg, e o pedido de tocar vale para ela.
        if (estadoAtual.value.pronto) {
            iniciarAoPreparar = iniciarAoPreparar || estadoAtual.value.tocando
            handler.removeCallbacks(relogio)
            geracao = transporte.comando(Comando.ABRIR, 0)
        }
        val atual = geracao
        tentativasDaReserva++
        val recodificar = tentativasDaReserva > 1
        val anterior = motor
        motor = null
        anterior?.release()
        estadoAtual.value = estadoAtual.value.copy(carregando = true, pronto = false, tocando = false, erro = null, preparandoComFfmpeg = 0)
        abertura = escopo.launch {
            try {
                val pronto = ReservaDoFfmpegNoPlayer.preparar(this@ServicoDoPlayer, fonte.uri, recodificar) { porcento ->
                    if (atual == geracao) estadoAtual.value = estadoAtual.value.copy(preparandoComFfmpeg = porcento)
                }
                if (atual != geracao) return@launch
                estadoAtual.value = estadoAtual.value.copy(preparandoComFfmpeg = null)
                val descritor = android.os.ParcelFileDescriptor.open(pronto, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                // O MediaPlayer guarda o descritor depois de setDataSource.
                AssetFileDescriptor(descritor, 0, pronto.length()).use { prepararMotor(fonte, it) }
            } catch (erro: CancellationException) {
                throw erro
            } catch (_: Exception) {
                if (atual == geracao) falhar("Nem o Android nem o FFmpeg conseguiram decodificar esta mídia.")
            }
        }
    }

    fun anexar(superficie: Surface?) {
        if (superficie != null && !superficie.isValid) return
        if (visor === superficie) return
        visor = superficie
        runCatching { motor?.setSurface(superficie); nucleo?.player?.setVideoSurface(superficie) }
    }

    private fun faixaTocando(media: MediaPlayer) =
        runCatching { media.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) }.getOrDefault(-1)

    fun trilhasDeAudio(): List<Pair<String, String>> = runCatching {
        val infos = motor?.trackInfo.orEmpty()
        infos.mapIndexedNotNull { indice, info ->
            if (info.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) {
                val idioma = info.language?.takeIf { it.isNotBlank() && it != "und" }
                "track-audio-$indice" to (if (idioma != null) "Áudio ${indice + 1} · $idioma" else "Áudio ${indice + 1}")
            } else null
        }
    }.getOrDefault(emptyList())

    fun selecionarTrilhaDeAudio(id: String) {
        val indice = id.removePrefix("track-audio-").toIntOrNull() ?: return
        runCatching { motor?.let { it.selectTrack(indice); estadoAtual.value = estadoAtual.value.copy(faixaDeAudio = indice) } }
    }

    fun reproduzir() {
        if (!estadoAtual.value.pronto || estadoAtual.value.tocando || inicioPendente) return
        if (primeiroPlano) {
            iniciarReproducao()
            return
        }
        inicioPendente = true
        try {
            startService(Intent(this, ServicoDoPlayer::class.java).setAction(ACIONAR)
                .putExtra(GERACAO, geracao).putExtra(INICIO_LOCAL, true))
        }
        catch (_: IllegalStateException) {
            inicioPendente = false
            erro("Abra o SLT Player para retomar a reprodução.")
        }
    }

    private fun iniciarReproducao() {
        val atual = estadoAtual.value
        if (motor == null && nucleo == null) return
        if (!atual.pronto || atual.tocando || (arquivo?.formato?.shr(8) == 2 && visor == null && !atual.soAudio)) return
        if (!primeiroPlano) {
            try {
                sessao.isActive = true
                ServiceCompat.startForeground(this, NOTIFICACAO, notificacao(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                primeiroPlano = true
            } catch (_: SecurityException) {
                sessao.isActive = false
                erro("O Android não autorizou a reprodução em segundo plano.")
                return
            }
        }
        if (audio.requestAudioFocus(foco) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            erro("A saída de áudio está ocupada.")
            pararPrimeiroPlano()
            return
        }
        runCatching {
            val avancado = nucleo
            aplicarVolume(atual.volume)
            if (avancado != null) {
                avancado.player.playbackParameters = parametrosDoNucleo(atual)
                if (avancado.player.playbackState == Player.STATE_ENDED) buscar(0)
                avancado.player.play()
            } else motor?.let { media -> aplicarAjustes(media, atual); media.start() }
        }.onSuccess {
            transporte.comando(Comando.REPRODUZINDO, geracao)
            handler.removeCallbacks(retirarNotificacao)
            estadoAtual.value = atual.copy(tocando = true, terminou = false, erro = null)
            publicarSessao()
            handler.removeCallbacks(relogio)
            handler.post(relogio)
        }.onFailure {
            audio.abandonAudioFocusRequest(foco)
            erro("Este dispositivo recusou o ajuste de reprodução.")
            pararPrimeiroPlano()
        }
    }

    fun pausar() {
        inicioPendente = false
        if (!estadoAtual.value.tocando) return
        runCatching { motor?.pause(); nucleo?.player?.pause() }
        transporte.comando(Comando.PAUSADO, geracao)
        atualizarPosicao()
        estadoAtual.value = estadoAtual.value.copy(tocando = false)
        audio.abandonAudioFocusRequest(foco)
        handler.removeCallbacks(relogio)
        handler.removeCallbacks(retirarNotificacao)
        handler.postDelayed(retirarNotificacao, 5 * 60_000L)
        publicarSessao()
    }

    private fun parar() {
        pausar()
        buscar(0)
        pararPrimeiroPlano()
        if (visor == null && arquivo?.formato?.shr(8) == 2) fechar()
    }

    fun buscar(ms: Long) {
        val atual = estadoAtual.value
        if (motor == null && nucleo == null) return
        if (!atual.pronto || atual.duracao <= 0) return
        val posicao = ms.coerceIn(0L, atual.duracao.toLong())
        metricas.iniciarBusca()
        val destino = transporte.comando(Comando.BUSCAR, geracao, posicao * 1000)
        if (destino == -1L) return
        if (destino >= 0) enviarSeekAtivo(destino)
    }

    private fun enviarSeekAtivo(microssegundos: Long) {
        val avancado = nucleo
        if (avancado == null) { motor?.let { enviarSeek(it, microssegundos) }; return }
        avancado.posicionarPcm(microssegundos / 1000)
        avancado.player.seekTo(microssegundos / 1000)
        handler.post {
            if (nucleo !== avancado) return@post
            val proximo = transporte.comando(Comando.BUSCOU, geracao, lerPosicao())
            if (proximo >= 0) enviarSeekAtivo(proximo)
            else if (proximo == -2L) { publicarPosicao(); guardarPosicao(); publicarSessao() }
        }
    }

    private fun enviarSeek(media: MediaPlayer, microssegundos: Long) {
        runCatching { media.seekTo(microssegundos / 1000, MediaPlayer.SEEK_CLOSEST) }.onSuccess {
            handler.postDelayed(seekExpirado, 2500)
        }.onFailure {
            transporte.comando(Comando.SEEK_REJEITADO, geracao, lerPosicao())
            publicarPosicao()
            erro("Não foi possível avançar neste arquivo.")
            publicarSessao()
        }
    }

    fun ajustar(
        velocidade: Float = estadoAtual.value.velocidade,
        semitons: Float = estadoAtual.value.semitons,
        modo: ModoDeTonalidade = estadoAtual.value.modoDeTonalidade,
        cents: Float = estadoAtual.value.cents,
    ) {
        val atual = estadoAtual.value
        if (motor == null && nucleo == null) return
        if (!atual.pronto || !velocidade.isFinite() || !semitons.isFinite() || !cents.isFinite()) return
        val proximo = atual.copy(velocidade = velocidade.coerceIn(.25f, 4f),
            semitons = semitons.coerceIn(-12f, 12f), cents = cents.coerceIn(-50f, 50f), modoDeTonalidade = modo, erro = null)
        if (atual.tocando && runCatching {
                motor?.let { aplicarAjustes(it, proximo) }
                nucleo?.player?.playbackParameters = parametrosDoNucleo(proximo)
            }.isFailure) {
            erro("Este dispositivo recusou o ajuste de reprodução.")
            return
        }
        estadoAtual.value = proximo
        publicarSessao()
    }

    /** Volume do Player (0 a 1); vale para os dois motores e é reaplicado ao trocar de motor. */
    fun volume(valor: Float) {
        if (!valor.isFinite()) return
        val v = valor.coerceIn(0f, 1f)
        aplicarVolume(v)
        estadoAtual.value = estadoAtual.value.copy(volume = v)
    }

    private fun aplicarVolume(v: Float) {
        runCatching { motor?.setVolume(v, v) }
        runCatching { nucleo?.player?.volume = v }
    }

    fun alternarRepeticao() {
        val atual = estadoAtual.value
        if (!atual.pronto) return
        runCatching {
            motor?.isLooping = !atual.repetir
            nucleo?.player?.repeatMode = if (atual.repetir) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
        }.onSuccess {
            estadoAtual.value = if (atual.repetir) atual.copy(repetir = false) else atual.copy(repetir = true, inicioAb = null, fimAb = null)
        }
    }

    fun fechar() {
        guardarPosicao()
        ultimoSalvamento = 0L
        preparadoParaRetomar = false
        iniciarAoPreparar = false
        erroAoPreparar = null
        transporte.comando(Comando.FECHAR, geracao)
        geracao = 0
        lendoTag?.cancel()
        lendoTag = null
        ganhoDaTag = null
        abertura?.cancel()
        abertura = null
        cancelamento?.cancel()
        cancelamento = null
        handler.removeCallbacks(relogio)
        handler.removeCallbacks(seekExpirado)
        audio.abandonAudioFocusRequest(foco)
        val anterior = motor
        motor = null
        anterior?.release()
        val avancado = nucleo
        nucleo = null
        avancado?.player?.release()
        arquivo = null
        visor = null
        inicioPendente = false
        estadoAtual.value = EstadoDoPlayer()
        publicarSessao()
        pararPrimeiroPlano()
    }

    private fun aplicarAjustes(media: MediaPlayer, estado: EstadoDoPlayer) {
        val tom = when (estado.modoDeTonalidade) {
            ModoDeTonalidade.MANTER -> 1f
            ModoDeTonalidade.ACOMPANHAR -> estado.velocidade
            ModoDeTonalidade.INDEPENDENTE -> 2.0.pow((estado.semitons + estado.cents / 100).toDouble() / 12).toFloat()
        }
        media.playbackParams = PlaybackParams().setSpeed(estado.velocidade)
            .setPitch(tom).setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_FAIL)
    }

    fun marcarIntervalo(fim: Boolean) {
        val atual = estadoAtual.value
        if (!atual.pronto || fim && (atual.inicioAb == null || atual.posicao <= atual.inicioAb)) return
        if (atual.repetir) alternarRepeticao()
        estadoAtual.value = if (fim) estadoAtual.value.copy(fimAb = atual.posicao)
            else estadoAtual.value.copy(inicioAb = atual.posicao, fimAb = null)
    }

    fun limparIntervalo() {
        estadoAtual.value = estadoAtual.value.copy(inicioAb = null, fimAb = null)
    }

    fun marcador(remover: Int? = null) {
        val atual = estadoAtual.value
        val uri = atual.uri ?: return
        if (!atual.pronto) return
        val marcadores = if (remover != null) atual.marcadores - remover
            else (atual.marcadores + atual.posicao).distinct().sorted().take(32)
        estadoAtual.value = atual.copy(marcadores = marcadores)
        memoria.salvar(uri, marcadores = marcadores)
    }

    fun quadro(direcao: Int) {
        val atual = estadoAtual.value
        if (atual.fps <= 0) return
        pausar()
        buscar(atual.posicao + direcao * (1000L / atual.fps).coerceAtLeast(1))
    }

    fun selecionarFaixa(faixa: FaixaDeReproducao) {
        runCatching {
            val avancado = nucleo?.player
            if (avancado == null) {
                motor?.selectTrack(faixa.indice) ?: return
                if (faixa.tipo == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO)
                    estadoAtual.value = estadoAtual.value.copy(faixaDeAudio = motor?.let(::faixaTocando)?.takeIf { it >= 0 } ?: faixa.indice)
            } else {
                val escolha = trilhasDoNucleo(avancado.currentTracks).getOrNull(faixa.indice) ?: return
                avancado.trackSelectionParameters = avancado.trackSelectionParameters.buildUpon()
                    .setOverrideForType(TrackSelectionOverride(escolha.first.mediaTrackGroup, escolha.second)).build()
            }
        }.onFailure { erro("Este dispositivo recusou a seleção da trilha.") }
    }

    private fun guardarPosicao() {
        val atual = estadoAtual.value
        val uri = atual.uri ?: return
        if (atual.pronto && !atual.terminou && (atual.posicao > 0 || preparadoParaRetomar)) memoria.salvar(uri, posicao = atual.posicao)
        preparadoParaRetomar = atual.posicao > 0
    }

    private fun atualizarPosicao() {
        if (transporte.comando(Comando.RELOGIO, geracao, lerPosicao()) != 0L) return
        publicarPosicao()
        nucleo?.let(::atualizarMedidores)
        val atual = estadoAtual.value
        if (atual.inicioAb != null && atual.fimAb != null && atual.posicao >= atual.fimAb) buscar(atual.inicioAb.toLong())
        val agora = android.os.SystemClock.elapsedRealtime()
        if (agora - ultimoSalvamento >= 5000) {
            guardarPosicao()
            ultimoSalvamento = agora
        }
    }

    internal fun lerPosicao() = runCatching { nucleo?.player?.currentPosition ?: motor?.currentPosition?.toLong() }
        .getOrNull()?.times(1000) ?: -1L

    private fun parametrosDoNucleo(atual: EstadoDoPlayer): PlaybackParameters {
        val pitch = when (atual.modoDeTonalidade) {
            ModoDeTonalidade.MANTER -> 1f
            ModoDeTonalidade.ACOMPANHAR -> atual.velocidade
            ModoDeTonalidade.INDEPENDENTE -> 2.0.pow((atual.semitons + atual.cents / 100).toDouble() / 12).toFloat()
        }
        return PlaybackParameters(atual.velocidade, pitch)
    }

    fun alternarNucleo() {
        val fonte = arquivo ?: return
        val atual = estadoAtual.value
        if (!atual.pronto) return
        if (nucleo != null) { voltarAoMotorPadrao(fonte, atual.tocando); return }
        abrirNucleo(fonte, 0)
    }

    fun mudarTaxaPcm(taxa: Int) {
        val fonte = arquivo ?: return
        val atual = estadoAtual.value
        if (!atual.pronto || !atual.nucleo || atual.taxaPcm == taxa || taxa !in listOf(0, 44100, 48000, 96000, 192000)) return
        abrirNucleo(fonte, taxa)
    }

    private fun abrirNucleo(fonte: Fonte, taxa: Int) {
        val atual = estadoAtual.value
        val padrao = motor
        val anterior = nucleo
        if (padrao == null && anterior == null) return
        val tocava = atual.tocando
        if (tocava) pausar()
        val origem = estadoAtual.value
        val novo = runCatching { AudioDoNucleo(this, taxa) }.getOrElse {
            if (tocava) reproduzir()
            erro("O processamento de áudio não está disponível neste dispositivo.")
            return
        }
        val trilhasAnteriores = anterior?.player?.trackSelectionParameters
        nucleo = novo
        anterior?.player?.release()
        var preparando = true
        estadoAtual.value = origem.copy(pronto = false, carregando = true)
        novo.player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (nucleo !== novo) return
                when (playbackState) {
                    Player.STATE_READY -> {
                        if (preparando) {
                            preparando = false
                            motor = null
                            padrao?.release()
                            novo.player.setVideoSurface(visor)
                            val ms = novo.player.duration.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
                            estadoAtual.value = estadoAtual.value.copy(pronto = true, carregando = false, nucleo = true, taxaPcm = taxa, duracao = ms)
                            atualizarFaixas(novo.player.currentTracks)
                            if (tocava) reproduzir()
                        } else if (estadoAtual.value.tocando) transporte.comando(Comando.REPRODUZINDO, geracao)
                        publicarSessao()
                    }
                    Player.STATE_BUFFERING -> if (estadoAtual.value.tocando) {
                        transporte.comando(Comando.BUFFER, geracao)
                        publicarSessao()
                    }
                    Player.STATE_ENDED -> concluirNoNucleo(fonte)
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (nucleo === novo) atualizarFaixas(tracks)
            }

            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                if (nucleo === novo && videoSize.width > 0 && videoSize.height > 0) estadoAtual.value = estadoAtual.value.copy(
                    proporcao = (videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height).coerceIn(.3f, 5f), alturaDoVideo = videoSize.height)
            }

            override fun onPlayerError(error: PlaybackException) {
                if (nucleo !== novo) return
                val mensagem = if (taxa == 0) "O processamento de áudio não está disponível neste dispositivo."
                    else "A saída de áudio recusou a taxa PCM."
                if (preparando && padrao != null && motor === padrao) {
                    nucleo = null
                    novo.player.release()
                    estadoAtual.value = origem.copy(erro = mensagem)
                    if (tocava) reproduzir()
                } else {
                    if (preparando) memoria.salvar(fonte.uri, posicao = origem.posicao)
                    voltarAoMotorPadrao(fonte, if (preparando) tocava else estadoAtual.value.tocando, mensagem)
                }
            }
        })
        if (trilhasAnteriores != null) novo.player.trackSelectionParameters = trilhasAnteriores
        novo.efeitos = origem.efeitos
        novo.duracaoPcm(origem.duracao)
        novo.posicionarPcm(origem.posicao.toLong())
        ganhoDaTag?.let(novo::ganhoDaTag)
        novo.visualizar = origem.visualizar
        novo.player.playbackParameters = parametrosDoNucleo(origem)
        novo.player.volume = origem.volume
        novo.player.repeatMode = if (origem.repetir) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        novo.player.setMediaItem(MediaItem.fromUri(fonte.uri), origem.posicao.toLong())
        novo.player.prepare()
    }

    private fun voltarAoMotorPadrao(fonte: Fonte, retomar: Boolean, motivo: String? = null) {
        guardarPosicao()
        val superficie = visor
        fechar()
        visor = superficie?.takeIf { it.isValid }
        abrir(fonte, iniciar = retomar, motivo = motivo)
    }

    private fun trilhasDoNucleo(tracks: Tracks): List<Pair<Tracks.Group, Int>> = tracks.groups.flatMap { grupo ->
        (0 until grupo.length).filter(grupo::isTrackSupported).map { grupo to it }
    }

    private fun atualizarFaixas(tracks: Tracks) {
        val opcoes = trilhasDoNucleo(tracks)
        val faixas = opcoes.mapIndexedNotNull { indice, (grupo, posicao) ->
            val tipo = when (grupo.type) {
                C.TRACK_TYPE_AUDIO -> MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO
                C.TRACK_TYPE_VIDEO -> MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO
                else -> return@mapIndexedNotNull null
            }
            val formato = grupo.getTrackFormat(posicao)
            FaixaDeReproducao(indice, tipo, formato.language ?: "und", formato.sampleMimeType)
        }
        val audio = opcoes.indexOfFirst { (grupo, posicao) -> grupo.type == C.TRACK_TYPE_AUDIO && grupo.isTrackSelected(posicao) }
        val video = opcoes.firstOrNull { (grupo, posicao) -> grupo.type == C.TRACK_TYPE_VIDEO && grupo.isTrackSelected(posicao) }
            ?.let { (grupo, posicao) -> grupo.getTrackFormat(posicao) }
        val tecnica = opcoes.filter { (grupo, posicao) -> grupo.isTrackSelected(posicao) }
            .mapNotNull { (grupo, posicao) -> grupo.getTrackFormat(posicao).sampleMimeType }.distinct().toMutableList()
        if (video != null) {
            if (video.width > 0 && video.height > 0) tecnica.add("${video.width} × ${video.height}")
            if (video.frameRate > 0) tecnica.add("${video.frameRate} fps")
            if (video.bitrate > 0) tecnica.add("${video.bitrate / 1000} kb/s")
            val cor = video.colorInfo
            val transferencia = when (cor?.colorTransfer) {
                C.COLOR_TRANSFER_ST2084 -> if (cor.hdrStaticInfo != null) "HDR10 (PQ)" else "PQ"
                C.COLOR_TRANSFER_HLG -> "HLG"
                else -> null
            }
            transferencia?.let(tecnica::add)
            when (cor?.colorSpace) {
                C.COLOR_SPACE_BT601 -> "BT.601"
                C.COLOR_SPACE_BT709 -> "BT.709"
                C.COLOR_SPACE_BT2020 -> "BT.2020"
                else -> null
            }?.let(tecnica::add)
            when (cor?.colorRange) {
                C.COLOR_RANGE_FULL -> traduz("Faixa completa")
                C.COLOR_RANGE_LIMITED -> traduz("Faixa limitada")
                else -> null
            }?.let(tecnica::add)
            if (transferencia != null && Build.VERSION.SDK_INT >= 33) tecnica.add(traduz("Saída TextureView em SDR"))
        }
        estadoAtual.value = estadoAtual.value.copy(faixas = faixas, faixaDeAudio = audio, tecnica = tecnica.joinToString(" · "),
            fps = video?.frameRate?.toInt()?.coerceAtLeast(0) ?: estadoAtual.value.fps)
    }

    private fun concluirNoNucleo(fonte: Fonte) {
        if (transporte.comando(Comando.FIM, geracao) != 0L) return
        val atual = estadoAtual.value
        if (atual.inicioAb != null && atual.fimAb != null) {
            buscar(atual.inicioAb.toLong())
            nucleo?.player?.play()
            transporte.comando(Comando.REPRODUZINDO, geracao)
            return
        }
        publicarPosicao()
        estadoAtual.value = estadoAtual.value.copy(tocando = false, terminou = true)
        memoria.salvar(fonte.uri, posicao = 0)
        audio.abandonAudioFocusRequest(foco)
        publicarSessao()
        pararPrimeiroPlano()
    }

    fun alternarSoAudio() {
        val avancado = nucleo?.player ?: return
        if (!avancado.currentTracks.containsType(C.TRACK_TYPE_AUDIO)) return
        val atual = estadoAtual.value
        avancado.trackSelectionParameters = avancado.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !atual.soAudio).build()
        estadoAtual.value = estadoAtual.value.copy(soAudio = !atual.soAudio)
    }

    fun visualizarAudio(mostrar: Boolean) {
        val avancado = nucleo ?: return
        avancado.visualizar = mostrar
        val atual = estadoAtual.value
        estadoAtual.value = atual.copy(visualizar = mostrar, espectro = null,
            formaDeOnda = if (mostrar) atual.uri?.let(formasDeOnda::get)?.toList().orEmpty() else emptyList())
    }

    private fun atualizarMedidores(avancado: AudioDoNucleo) {
        val atual = estadoAtual.value
        var estado = atual.copy(pico = avancado.pico, rms = avancado.rms, canaisDaFonte = avancado.canaisDaFonte)
        val uri = atual.uri
        if (uri != null && atual.visualizar && atual.duracao > 0) {
            val forma = formasDeOnda.getOrPut(uri) {
                if (formasDeOnda.size >= 24) formasDeOnda.remove(formasDeOnda.keys.first())
                FloatArray(pontosDaOnda)
            }
            val indice = ((atual.posicao.toLong() * forma.size) / atual.duracao).toInt().coerceIn(0, forma.lastIndex)
            forma[indice] = maxOf(forma[indice], avancado.pico)
            estado = estado.copy(espectro = avancado.espectro() ?: atual.espectro, formaDeOnda = forma.toList())
        }
        estadoAtual.value = estado
    }

    fun efeitos(configuracao: EfeitosDoPlayer) {
        val avancado = nucleo ?: return
        avancado.efeitos = configuracao
        estadoAtual.value = estadoAtual.value.copy(efeitos = configuracao)
        if (!configuracao.normalizar || ganhoDaTag != null || lendoTag?.isActive == true) return
        val uri = arquivo?.uri ?: return
        val geracaoDaTag = geracao
        lendoTag = escopo.launch {
            val ganho = kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                runCatching {
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBounded(1024 * 1024) }
                    bytes?.let(PlayerNative::audioTagGain)?.takeIf(Float::isFinite) ?: 0f
                }.getOrDefault(0f)
            }
            if (geracao != geracaoDaTag) return@launch
            ganhoDaTag = ganho
            nucleo?.ganhoDaTag(ganho)
        }
    }

    private fun publicarPosicao() {
        val microssegundos = transporte.comando(Comando.POSICAO, geracao)
        if (microssegundos >= 0) estadoAtual.value = estadoAtual.value.copy(posicao = (microssegundos / 1000).toInt())
    }

    private fun erro(mensagem: String) { estadoAtual.value = estadoAtual.value.copy(erro = mensagem) }

    private fun falhar(mensagem: String) {
        val uri = arquivo?.uri
        transporte.comando(Comando.FALHOU, geracao)
        fechar()
        estadoAtual.value = EstadoDoPlayer(uri = uri, erro = mensagem)
    }

    private fun pararPrimeiroPlano() {
        handler.removeCallbacks(retirarNotificacao)
        if (!primeiroPlano) return
        primeiroPlano = false
        sessao.isActive = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun publicarSessao() {
        val atual = estadoAtual.value
        val estado = when {
            transporte.comando(Comando.ESTADO, geracao) == 5L -> PlaybackState.STATE_BUFFERING
            atual.tocando -> PlaybackState.STATE_PLAYING
            atual.pronto -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_NONE
        }
        var acoes = PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP
        if (atual.duracao > 0) acoes = acoes or PlaybackState.ACTION_SEEK_TO
        sessao.setPlaybackState(PlaybackState.Builder().setActions(acoes)
            .setState(estado, atual.posicao.toLong(), if (atual.tocando) atual.velocidade else 0f).build())
        if (primeiroPlano) notificacoes.notify(NOTIFICACAO, notificacao())
    }

    /** Sem capa, o Android repete o ícone pequeno no lugar da imagem. */
    private val capa by lazy { BitmapFactory.decodeResource(resources, R.drawable.capa_slt_player) }

    private fun abrirTela() = PendingIntent.getActivity(this, NOTIFICACAO, Intent(this, telaDoPlayer)
        .setAction(ABRIR_TELA), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    // O endereço separa um arquivo do outro. Sem ele, o aviso atrasado de que a notificação anterior saiu
    // chegaria com a geração atual e pararia o arquivo que acabou de abrir.
    private fun acao(acao: String, id: Int) = PendingIntent.getService(this, id,
        Intent(this, ServicoDoPlayer::class.java).setAction(acao).setData(Uri.parse("slt-player:$geracao")).putExtra(GERACAO, geracao),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notificacao(): Notification {
        val tocar = estadoAtual.value.tocando
        return Notification.Builder(this, CANAL).setSmallIcon(R.drawable.ic_slt_player).setLargeIcon(capa)
            .setContentTitle(arquivo?.nome ?: "SLT Player").setContentText("SLT Player")
            .setContentIntent(abrirTela()).setOnlyAlertOnce(true).setOngoing(tocar)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setDeleteIntent(acao(PARAR, 3))
            .setStyle(Notification.MediaStyle().setMediaSession(sessao.sessionToken).setShowActionsInCompactView(0, 1))
            .addAction(Notification.Action.Builder(Icon.createWithResource(this,
                if (tocar) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play),
                traduz(if (tocar) "Pausar" else "Reproduzir"), acao(if (tocar) PAUSAR else ACIONAR, if (tocar) 2 else 1)).build())
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                traduz("Parar"), acao(PARAR, 3)).build())
            .build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        fechar()
        stopSelf()
    }

    override fun onDestroy() {
        fechar()
        transporte.close()
        escopo.cancel()
        sessao.release()
        unregisterReceiver(foneDesconectado)
        super.onDestroy()
    }

    companion object {
        const val ABRIR_TELA = "br.com.smellsliketech.converter.player.ABRIR"
        /** Atividade que mostra o Player agora: a notificação volta para ela (avulsa ou no app). */
        @Volatile var telaDoPlayer: Class<out android.app.Activity> = MainActivity::class.java
        private const val ACIONAR = "player.play"
        private const val PAUSAR = "player.pause"
        private const val PARAR = "player.stop"
        private const val ATRASO_DO_CARTAO_MS = 4_000L
        private const val GERACAO = "geracao"
        private const val INICIO_LOCAL = "inicio-local"
        private const val CANAL = "slt-player-media"
        private const val NOTIFICACAO = 4720
    }
}
