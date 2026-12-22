using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using SmellsLikeTech.Converter.Composition;
using SmellsLikeTech.Converter.Desktop.Services;
using SmellsLikeTech.Converter.Desktop.ViewModels;

namespace SmellsLikeTech.Converter.Desktop;

public partial class App : Application
{
    private static AppServices? services;
    private static QueueViewModel? queueViewModel;

    public App()
    {
        InitializeComponent();

        // Sem isto, uma falha em manipulador async void some sem deixar rastro e o
        // aplicativo parece apenas "não fazer nada".
        UnhandledException += OnUnhandledException;
    }

    private void OnUnhandledException(object sender, Microsoft.UI.Xaml.UnhandledExceptionEventArgs args)
    {
        if (services is not null)
        {
            services.Log.Error(Linguagem.T("unhandled_ui_exception"), args.Message, args.Exception);
        }

        // A conversão de verdade roda isolada na fila: manter a janela viva é melhor
        // do que derrubar o aplicativo por um erro de interface.
        args.Handled = true;
    }

    /// <summary>Disponível a partir do fim da abertura.</summary>
    public static AppServices Services => services
        ?? throw new InvalidOperationException("Os serviços do aplicativo ainda não foram inicializados.");

    public static QueueViewModel QueueViewModel => queueViewModel
        ?? throw new InvalidOperationException("A fila ainda não foi inicializada.");

    public static bool IsReady => services is not null;

    public static Window? MainWindow { get; private set; }

    internal static bool IsRockPrecisionStudio =>
#if ROCK_PRECISION_STUDIO
        true;
#else
        false;
#endif

    /// <summary>Pedido da linha de comando: arquivo associado, estúdio ou conversão.</summary>
    internal static LaunchRequest? StartupRequest { get; } = LaunchRequest.Parse(Environment.GetCommandLineArgs().Skip(1));

    protected override async void OnLaunched(LaunchActivatedEventArgs args)
    {
        var request = IsRockPrecisionStudio ? null : StartupRequest;
        if (request is { IsPlayer: true })
        {
            // SLT Player em processo próprio, sem a abertura: um segundo arquivo vai
            // para o Player que já está aberto.
            if (await PlayerPipe.TryForwardAsync(PlayerPipe.PlayerName, request))
            {
                Exit();
                return;
            }
            var player = new PlayerWindow(request.Paths);
            RegisterMainWindow(player);
            player.Activate();
            return;
        }
        if (request is not null && await PlayerPipe.TryForwardAsync(PlayerPipe.LauncherName, request))
        {
            Exit();
            return;
        }
        var splash = new SplashWindow();
        splash.Activate();
    }

    internal static async Task InitializeServicesAsync(IProgress<StartupStage>? progress = null, bool companion = false)
    {
        if (IsRockPrecisionStudio)
        {
            var root = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "SLTRockPrecisionStudio");
            var model = Path.Combine(AppContext.BaseDirectory, "Modelos", $"{Engine.Music.MusicTools.RockModelId}.onnx");
            Environment.SetEnvironmentVariable("SLT_MUSIC_ROCK_PRECISION_ONNX", model);
            services ??= await AppServices.StartAsync(progress, initialPaths: new Infrastructure.Storage.ConverterPaths(root));
            return;
        }

        services ??= await AppServices.StartAsync(progress, companion: companion, remoteMotor: true);
        if (companion) return;
        // Revogação e ativação da licença com rede, sem atrasar a abertura (LIC-01, PAY-01).
        _ = Task.Run(() => services.SyncLicenseAsync());
    }

    internal static void RegisterMainWindow(Window window) => MainWindow = window;

    internal static void CreateQueueViewModel(DispatcherQueue dispatcher)
    {
        queueViewModel ??= new QueueViewModel(Services.Queue, dispatcher);
    }

    internal static async Task ShutdownAsync()
    {
        queueViewModel?.Dispose();
        queueViewModel = null;

        if (services is not null)
        {
            await services.DisposeAsync();
            services = null;
        }
    }
}
