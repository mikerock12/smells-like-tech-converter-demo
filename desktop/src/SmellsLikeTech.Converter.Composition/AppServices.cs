using System.Net.Http.Json;
using SmellsLikeTech.Converter.Core.Abstractions;
using SmellsLikeTech.Converter.Core.Licensing;
using SmellsLikeTech.Converter.Core.Options;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Core.Queue;
using SmellsLikeTech.Converter.Engine.Documents;
using SmellsLikeTech.Converter.Engine.Dubbing;
using SmellsLikeTech.Converter.Engine.FFmpeg;
using SmellsLikeTech.Converter.Engine.Image;
using SmellsLikeTech.Converter.Engine.Music;
using SmellsLikeTech.Converter.Engine.Speech;
using SmellsLikeTech.Converter.Engine.Studio;
using SmellsLikeTech.Converter.Infrastructure.CloudSync;
using SmellsLikeTech.Converter.Infrastructure.Configuration;
using SmellsLikeTech.Converter.Infrastructure.Database;
using SmellsLikeTech.Converter.Infrastructure.Execution;
using SmellsLikeTech.Converter.Infrastructure.Hardware;
using SmellsLikeTech.Converter.Infrastructure.Logging;
using SmellsLikeTech.Converter.Infrastructure.Media;
using SmellsLikeTech.Converter.Infrastructure.Recovery;
using SmellsLikeTech.Converter.Infrastructure.Remote;
using SmellsLikeTech.Converter.Infrastructure.Storage;

namespace SmellsLikeTech.Converter.Composition;

/// <summary>Etapa real da inicializacao, exibida na abertura.</summary>
public sealed record StartupStage(string Message, double Progress);

/// <summary>
/// Composicao do aplicativo. A interface nunca instancia FFmpeg, ImageMagick, Whisper
/// ou SAPI: ela pede um job a fila, e a fila escolhe o motor.
/// </summary>
public sealed class AppServices : IAsyncDisposable
{
    private FfmpegOptions ffmpeg;
    private string? activeCloudRecoveryId;

    private AppServices(
        ConverterPaths paths,
        bool useLegacyRockPath,
        FileLog log,
        ConverterDatabase database,
        SettingsStore settingsStore,
        SqliteJobHistoryStore history,
        AppSettings settings,
        FfmpegOptions ffmpegOptions,
        HardwareInfo hardware,
        string? remoteFolder)
    {
        Paths = paths;
        Log = log;
        Database = database;
        SettingsStore = settingsStore;
        History = history;
        Settings = settings;
        ffmpeg = ffmpegOptions;
        Hardware = hardware;

        Processes = new ProcessRunner();
        Models = new WhisperModelCatalog(paths.WhisperModels);
        ModelInstaller = new WhisperModelInstaller(Models, log);
        TtsEngine = new KokoroTtsEngine();
        TextRecognizer = new WindowsTextRecognizer();

        var probe = new FfprobeInspector(() => ffmpeg, Processes);
        MediaProbe = probe;
        Inspector = new CompositeMediaInspector([probe, new MagickImageInspector()]);

        Remote = remoteFolder is null ? null : new RemoteMotorService(remoteFolder, () => MusicHttp.Value, text => log.Write(LogChannel.App, text));
        var transcriber = new WhisperTranscriptionEngine(
            () => ffmpeg,
            Processes,
            probe,
            Models,
            () => Settings.MaxTranscriptionMinutes,
            log,
            Remote);

        Transcriber = transcriber;
        AsrCache = new PlayerAsrCache(Path.Combine(paths.Cache, "player-legendas-automaticas"));
        SavedSubtitles = new PlayerSavedSubtitles(Path.Combine(paths.Root, "player", "legendas-salvas"));
        Translation = new PlayerTranslation(Path.Combine(paths.Models, "traducao"), Http, (model, folder) => new PlayerTranslationOnnx(model, folder));

        Studio = new StudioEngine(
            () => ffmpeg,
            Processes,
            probe,
            transcriber,
            log,
            Path.Combine(AppContext.BaseDirectory, "fontes"));

        MusicLibrary = new MusicLibrary(paths.Root);
        VstLibrary = new MusicVstLibrary(paths.Root);
        MusicTools = new MusicTools(() => ffmpeg.FfmpegPath, Processes, Path.Combine(paths.Temp, "musica"), paths.Models, useLegacyRockPath: useLegacyRockPath, vstLibrary: VstLibrary, remote: Remote);
        Dubbing = new DubbingEngine(() => ffmpeg, Processes, probe, MusicTools, transcriber, Models, ModelInstaller, SavedSubtitles, paths.Root, paths.Models, () => MusicHttp.Value, log, Remote);
        CloudSync = new WindowsCloudSyncService(paths.Root, MusicHttp.Value);
        Recovery = new WorkRecoveryStore(paths.Root);
        EmbeddedSubtitles = new EmbeddedSubtitles(() => ffmpeg, Processes);

        var engines = new IConversionEngine[]
        {
            new MusicEngine(MusicTools, () => MusicHttp.Value),
            Dubbing,
            new FfmpegEngine(() => ffmpeg, Processes, probe, log, Remote),
            new MagickImageEngine(log),
            transcriber,
            Studio,
            new SpeechSynthesisEngine(
                TtsEngine,
                () => ffmpeg,
                Processes,
                () => Settings.MaxTextToSpeechCharacters,
                log,
                new DocumentTextReader(TextRecognizer)),
            new PdfDocumentEngine(TextRecognizer, log),
            new OcrImageEngine(TextRecognizer, log),
            new PdfImageEngine(log),
            new PdfAssemblyEngine(log),
            new PlannedDocumentEngine()
        };

        Queue = new ConversionQueue(
            engines,
            new JobWorkspaceFactory(paths),
            history,
            log,
            settings.ToQueueSettings(),
            () => WindowsExecutionLease.TryAcquire(log));

        Queue.JobEnqueued += (_, job) => Recovery.RecordConversionJob(job);
        Queue.JobChanged += (_, snapshot) =>
        {
            var id = snapshot.Id.ToString("N");
            if (snapshot.Status is Core.Jobs.JobStatus.Completed or Core.Jobs.JobStatus.Failed or Core.Jobs.JobStatus.Cancelled)
            {
                Recovery.Complete(id);
                return;
            }

            int? pct = snapshot.Progress is double progress ? (int)Math.Round(progress * 100.0) : null;
            Recovery.UpdateProgress(id, pct, snapshot.Message);
        };

        CloudSync.OperationStarted += isBackup =>
        {
            var id = isBackup ? "cloud-backup" : "cloud-sync";
            activeCloudRecoveryId = id;
            Recovery.RecordOperation(
                id,
                isBackup ? WorkRecoveryStore.KindCloudBackup : WorkRecoveryStore.KindCloudSync,
                isBackup ? "Backup na nuvem SLT Cloud" : "Sincronização SLT Cloud");
        };
        CloudSync.ProgressChanged += progress =>
        {
            if (progress.IsActive && activeCloudRecoveryId is { } id)
            {
                Recovery.UpdateProgress(id, (int)Math.Round(progress.Percent), progress.Phase);
            }
        };
        CloudSync.SyncCompleted += _ =>
        {
            activeCloudRecoveryId = null;
            Recovery.Complete("cloud-sync");
            Recovery.Complete("cloud-backup");
        };
    }

    public ConverterPaths Paths { get; }
    public FileLog Log { get; }
    public ConverterDatabase Database { get; }
    public SettingsStore SettingsStore { get; }
    public SqliteJobHistoryStore History { get; }
    public ProcessRunner Processes { get; }
    public ConversionQueue Queue { get; }
    public CompositeMediaInspector Inspector { get; }
    public FfprobeInspector MediaProbe { get; }
    /// <summary>Legendas dentro de MKV/MP4, listadas e extraídas pelo FFmpeg para o Player.</summary>
    public EmbeddedSubtitles EmbeddedSubtitles { get; }

    /// <summary>Whisper do Converter, usado também pela legenda automática do Player.</summary>
    public WhisperTranscriptionEngine Transcriber { get; }

    /// <summary>Legendas automáticas já transcritas, pela impressão digital do arquivo.</summary>
    public PlayerAsrCache AsrCache { get; }
    /// <summary>Legendas que a pessoa salvou para cada vídeo, com a sincronia.</summary>
    public PlayerSavedSubtitles SavedSubtitles { get; }
    /// <summary>Tradutor local de legendas do Player (OPUS-MT), com os modelos baixados sob demanda.</summary>
    public PlayerTranslation Translation { get; }
    /// <summary>O estudio: exporta pela fila e monta as previas da tela do estudio.</summary>
    public StudioEngine Studio { get; }
    /// <summary>A criacao musical: projetos no disco e as ferramentas (importar, exportar, separar).</summary>
    public MusicLibrary MusicLibrary { get; }
    public MusicTools MusicTools { get; }
    /// <summary>A dublagem de vídeos: modelos, requisitos e o motor da fila.</summary>
    public DubbingEngine Dubbing { get; }
    /// <summary>A VPS ou o Colab do cliente como motor dos modelos pesados. Só no aplicativo com janela.</summary>
    public RemoteMotorService? Remote { get; }
    /// <summary>Biblioteca de VST3 gratuitos: os incluídos no instalador e os extras baixados.</summary>
    public MusicVstLibrary VstLibrary { get; }
    /// <summary>Sincronização opcional Google Drive, lixeira 90 dias e backups portáveis .sltbackup.</summary>
    public WindowsCloudSyncService CloudSync { get; }
    /// <summary>Diário de recuperação de trabalhos interrompidos por fechamento abrupto ou pausados para continuar depois.</summary>
    public WorkRecoveryStore Recovery { get; }
    private static readonly Lazy<HttpClient> MusicHttp = new(() => new HttpClient { Timeout = TimeSpan.FromMinutes(20) });
    public HttpClient Http => MusicHttp.Value;
    public WhisperModelCatalog Models { get; }
    public WhisperModelInstaller ModelInstaller { get; }
    public ITtsEngine TtsEngine { get; }
    public WindowsTextRecognizer TextRecognizer { get; }
    public HardwareInfo Hardware { get; private set; }
    public AppSettings Settings { get; private set; }

    public bool FfmpegAvailable => ExecutableGuard.Locate(Settings.FfmpegPath) is not null;
    public bool FfprobeAvailable => ExecutableGuard.Locate(Settings.FfprobePath) is not null;

    public static async Task<AppServices> StartAsync(
        IProgress<StartupStage>? progress = null,
        CancellationToken cancellationToken = default,
        ConverterPaths? initialPaths = null,
        bool companion = false,
        bool remoteMotor = false,
        string? remoteFolder = null)
    {
        var paths = initialPaths ?? ConverterPaths.CreateDefault();
        progress?.Report(new StartupStage($"Preparando pastas em {paths.Root}", 0.08));
        paths.EnsureCreated();

        var log = new FileLog(paths);

        progress?.Report(new StartupStage("Abrindo o banco local (SQLite)", 0.26));
        var database = new ConverterDatabase(paths);
        await database.InitializeAsync(cancellationToken);

        progress?.Report(new StartupStage("Lendo configurações e presets", 0.42));
        var settingsStore = new SettingsStore(database);
        var settings = await settingsStore.LoadAsync(cancellationToken);
        if (string.IsNullOrEmpty(settings.LicenseDeviceId))
        {
            settings = settings with { LicenseDeviceId = Convert.ToHexStringLower(System.Security.Cryptography.RandomNumberGenerator.GetBytes(16)) };
            await settingsStore.SaveAsync(settings, cancellationToken);
        }

        // A primeira abertura marca o inicio dos sete dias de teste do aplicativo.
        if (string.IsNullOrWhiteSpace(settings.FirstRunAt))
        {
            settings = settings with { FirstRunAt = DateTimeOffset.UtcNow.ToString("O") };
            await settingsStore.SaveAsync(settings, cancellationToken);
        }

        // A raiz configurada pode ser diferente da padrao.
        if (initialPaths is null && !string.IsNullOrWhiteSpace(settings.RootDirectory)
            && !string.Equals(settings.RootDirectory, paths.Root, StringComparison.OrdinalIgnoreCase))
        {
            paths = new ConverterPaths(settings.RootDirectory);
            paths.EnsureCreated();
        }

        var history = new SqliteJobHistoryStore(database);
        var processes = new ProcessRunner();

        progress?.Report(new StartupStage("Detectando CPU, GPU e aceleração de vídeo", 0.60));
        // O SLT Player abre em processo próprio e não converte: os testes de codificador
        // e a limpeza de temporários ficam com o Launcher, que pode estar com trabalhos rodando.
        var hardware = await new HardwareProbe(paths, processes)
            .DescribeAsync(settings.FfmpegPath, cancellationToken, detectEncoders: !companion);

        progress?.Report(new StartupStage("Registrando motores de conversão", 0.82));
        var ffmpegOptions = BuildFfmpegOptions(settings, hardware);
        var services = new AppServices(
            paths, initialPaths is null, log, database, settingsStore, history, settings, ffmpegOptions, hardware,
            remoteMotor && !companion ? remoteFolder ?? RemoteFolder(initialPaths) : null);

        if (!companion)
        {
            progress?.Report(new StartupStage("Limpando temporários antigos", 0.93));
            new RetentionService(paths, log)
                .RunStartupCleanup(TimeSpan.FromHours(Math.Clamp(settings.FailedJobRetentionHours, 1, 168)));
        }

        log.Write(LogChannel.App, $"{(companion ? "SLT Player iniciado" : "Aplicativo iniciado")} · raiz {paths.Root} · {hardware.CpuName}");
        progress?.Report(new StartupStage("Pronto", 1));
        return services;
    }

    /// <summary>No perfil do usuário: as chaves SSH e o Colab CLI não ficam na pasta de trabalho de um HD compartilhado.</summary>
    private static string RemoteFolder(ConverterPaths? isolated) => isolated is null
        ? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "SmellsLikeTechConverter", "MotorRemoto")
        : Path.Combine(isolated.Root, "MotorRemoto");

    public async Task ApplySettingsAsync(AppSettings settings, CancellationToken cancellationToken = default)
    {
        await SettingsStore.SaveAsync(settings, cancellationToken);
        Settings = settings;

        Hardware = await new HardwareProbe(Paths, Processes)
            .DescribeAsync(settings.FfmpegPath, cancellationToken);
        ffmpeg = BuildFfmpegOptions(settings, Hardware);
        Queue.Settings = settings.ToQueueSettings();
        Log.Write(LogChannel.App, "Configurações atualizadas.");
    }

    public string OutputDirectory => Settings.ResolveOutputDirectory(Paths);

    /// <summary>
    /// Em que pe o aplicativo esta: licenciado, em teste ou com o teste vencido. So o
    /// aplicativo com janela consulta isto; o plugin e gratuito e nunca pergunta.
    /// </summary>
    public DesktopAccessState EvaluateDesktopAccess()
    {
        var agora = DateTimeOffset.UtcNow;
        // A primeira abertura mais antiga entre o banco, o registro e ProgramData (DESK-01).
        primeiraAbertura ??= TrialAnchor.Reconcile(Settings.FirstRunAt, agora);
        var contexto = new LicenseContext
        {
            RevokedIds = SignedDocuments.RevokedIds(Settings.LicenseRevocationList),
            DeviceId = Settings.LicenseDeviceId,
            ActivationReceipt = Settings.LicenseActivation,
            RefusedForDeviceLimit = Settings.LicenseRefusedForDeviceLimit,
            KeyStoredAt = Data(Settings.LicenseKeyStoredAt),
            LastSeenAt = Data(Settings.LastSeenAt),
        };
        return TrialPolicy.Evaluate(Settings.LicenseKey, primeiraAbertura.Value, agora, contexto);
    }

    private DateTimeOffset? primeiraAbertura;

    private static DateTimeOffset? Data(string? texto) =>
        DateTimeOffset.TryParse(texto, System.Globalization.CultureInfo.InvariantCulture, System.Globalization.DateTimeStyles.AssumeUniversal, out var data) ? data : null;

    private const string SiteDaLicenca = "https://converter.smellsliketech.com.br";

    /// <summary>
    /// Com rede, uma vez por abertura: baixa a lista assinada de revogadas (no maximo uma vez
    /// por dia) e registra este aparelho para a chave (LIC-01). Sem rede, nada muda: a chave
    /// continua valendo, e a ativacao tem sete dias de tolerancia. Nunca derruba o app.
    /// </summary>
    public async Task SyncLicenseAsync(CancellationToken cancellationToken = default)
    {
        try
        {
            var agora = DateTimeOffset.UtcNow;
            var atual = Settings;
            if (Data(atual.LastSeenAt) is not { } visto || visto < agora) atual = atual with { LastSeenAt = agora.ToString("O") };
            if (string.IsNullOrEmpty(atual.LicenseDeviceId))
                atual = atual with { LicenseDeviceId = Convert.ToHexString(System.Security.Cryptography.RandomNumberGenerator.GetBytes(16)).ToLowerInvariant() };

            using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(15) };
            if (Data(atual.LicenseRevocationCheckedAt) is not { } checada || agora - checada > TimeSpan.FromDays(1))
            {
                var texto = await http.GetStringAsync($"{SiteDaLicenca}/api/licenca/revogadas", cancellationToken);
                if (SignedDocuments.RevokedIds(texto) is not null)
                    atual = atual with { LicenseRevocationList = texto.Trim(), LicenseRevocationCheckedAt = agora.ToString("O") };
            }

            var verificacao = LicenseVerifier.Verify(atual.LicenseKey);
            if (verificacao is { Status: LicenseStatus.Valid, Claims: { UnlocksDesktop: true, Version: 1 } claims }
                && !SignedDocuments.ActivationMatches(atual.LicenseActivation, claims.Id, atual.LicenseDeviceId))
            {
                using var resposta = await http.PostAsJsonAsync($"{SiteDaLicenca}/api/licenca/ativar",
                    new { chave = atual.LicenseKey, dispositivo = atual.LicenseDeviceId, plataforma = "windows" }, cancellationToken);
                if (resposta.IsSuccessStatusCode)
                {
                    var corpo = await resposta.Content.ReadFromJsonAsync<System.Text.Json.JsonElement>(cancellationToken);
                    var ativacao = corpo.GetProperty("ativacao").GetString() ?? string.Empty;
                    if (SignedDocuments.ActivationMatches(ativacao, claims.Id, atual.LicenseDeviceId))
                        atual = atual with { LicenseActivation = ativacao, LicenseRefusedForDeviceLimit = string.Empty };
                }
                else if (resposta.StatusCode == System.Net.HttpStatusCode.Conflict)
                {
                    atual = atual with { LicenseRefusedForDeviceLimit = claims.Id };
                    Log.Write(LogChannel.App, $"Licença {claims.Id} no limite de aparelhos.");
                }
            }

            if (atual != Settings)
            {
                Settings = atual;
                await SettingsStore.SaveAsync(atual, cancellationToken);
            }
        }
        catch (Exception e) when (e is HttpRequestException or TaskCanceledException or System.Text.Json.JsonException or KeyNotFoundException or InvalidOperationException)
        {
            Log.Write(LogChannel.App, "Licença: sem conexão para sincronizar agora.");
        }
    }

    /// <summary>Guarda a chave colada em Configuracoes, depois de verificada.</summary>
    public async Task<LicenseVerification> ActivateLicenseAsync(string key, CancellationToken cancellationToken = default)
    {
        var verification = LicenseVerifier.Verify(key);
        if (verification.Claims is { Version: 2 } v2 && v2.MachineCode != Settings.LicenseDeviceId)
            return new LicenseVerification(LicenseStatus.WrongDevice, null);
        if (verification.Status == LicenseStatus.Valid && verification.Claims is { UnlocksDesktop: true } valid && !valid.IsExpired(DateTimeOffset.UtcNow))
        {
            Settings = Settings with
            {
                LicenseKey = key.Trim(),
                LicenseKeyStoredAt = DateTimeOffset.UtcNow.ToString("O"),
                LicenseActivation = string.Empty,
                LicenseRefusedForDeviceLimit = string.Empty,
            };
            await SettingsStore.SaveAsync(Settings, cancellationToken);
            Log.Write(LogChannel.App, $"Licença ativada · pedido {verification.Claims.Id} · plano {verification.Claims.Plan}");
            await SyncLicenseAsync(cancellationToken);
        }

        return verification;
    }

    public async Task RemoveLicenseAsync(CancellationToken cancellationToken = default)
    {
        Settings = Settings with { LicenseKey = string.Empty };
        await SettingsStore.SaveAsync(Settings, cancellationToken);
        Log.Write(LogChannel.App, "Licença removida deste computador.");
    }

    private static FfmpegOptions BuildFfmpegOptions(AppSettings settings, HardwareInfo hardware)
    {
        var preference = settings.Acceleration == HardwareAcceleration.Automatic
            ? hardware.PreferredAcceleration
            : settings.Acceleration;

        try
        {
            return FfmpegOptions.Resolve(
                settings.FfmpegPath,
                settings.FfprobePath,
                hardware.HardwareEncoders,
                preference);
        }
        catch (Core.ConversionException)
        {
            // Caminho configurado invalido: volta ao nome simples resolvido pelo PATH.
            return FfmpegOptions.Resolve("ffmpeg", "ffprobe", hardware.HardwareEncoders, preference);
        }
    }

    public async ValueTask DisposeAsync()
    {
        await Queue.DisposeAsync();
        if (Remote is not null) await Remote.DisposeAsync();
        (TtsEngine as IDisposable)?.Dispose();
        Log.Dispose();
    }
}
