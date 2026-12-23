using Microsoft.UI.Xaml;
using SmellsLikeTech.Converter.Core.Media;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Desktop.Pages;
using SmellsLikeTech.Converter.Desktop.Services;

namespace SmellsLikeTech.Converter.Desktop;

/// <summary>
/// SLT Player em processo e janela próprios: arquivos associados abrem aqui direto,
/// sem a abertura do aplicativo completo. Estúdios e conversão ficam com o Launcher,
/// que mantém o SLT Cloud e a fila em segundo plano.
/// </summary>
public sealed partial class PlayerWindow : Window
{
    private readonly CancellationTokenSource lease = new();
    private Task? listening;
    private CloudSyncTray? cloud;

    public PlayerWindow(IReadOnlyList<string> paths)
    {
        InitializeComponent();
        if (Content is FrameworkElement raiz && Linguagem.Pacotes.DaDireitaParaEsquerda)
            raiz.FlowDirection = FlowDirection.RightToLeft;
        var kind = paths.Count > 0 ? PlayerFileKinds.KindOf(paths[0]) : "";
        var icon = BrandInfo.AssetPath(kind is "audio" or "video" or "image" or "document" ? $"player-{kind}.ico" : "icon.ico");
        if (!File.Exists(icon)) icon = BrandInfo.AssetPath("icon.ico");
        if (File.Exists(icon)) AppWindow.SetIcon(icon);
        if (paths.Count > 0) Title = $"{Path.GetFileName(paths[0])} — SLT Player";
        // Janela de player: 70% da área útil, no centro do monitor onde abriu.
        var area = Microsoft.UI.Windowing.DisplayArea.GetFromWindowId(AppWindow.Id, Microsoft.UI.Windowing.DisplayAreaFallback.Primary).WorkArea;
        var width = Math.Max(640, area.Width * 7 / 10);
        var height = Math.Max(420, area.Height * 7 / 10);
        AppWindow.MoveAndResize(new Windows.Graphics.RectInt32(area.X + (area.Width - width) / 2, area.Y + (area.Height - height) / 2, width, height));
        RootGrid.Loaded += async (_, _) => await StartAsync(paths);
        Closed += OnClosed;
    }

    private async Task StartAsync(IReadOnlyList<string> paths)
    {
        try
        {
            await App.InitializeServicesAsync(companion: true);
        }
        catch (Exception exception)
        {
            OpeningText.Text = Linguagem.T("Falha ao iniciar: {0}", exception.Message);
            return;
        }
        Opening.Visibility = Visibility.Collapsed;
        cloud = new CloudSyncTray();
        PlayerFrame.Navigate(typeof(PlayerPage), paths);
        if (PlayerFrame.Content is PlayerPage page) page.UseCompactLayout();
        listening = PlayerPipe.ListenAsync(PlayerPipe.PlayerName, request => DispatcherQueue.TryEnqueue(async () =>
        {
            Activate();
            if (request.Paths.Count > 0 && PlayerFrame.Content is PlayerPage current)
            {
                Title = $"{Path.GetFileName(request.Paths[0])} — SLT Player";
                await current.AddPathsAsync(request.Paths, fromPicker: true, play: true);
            }
        }), lease.Token);
    }

    private async void OnClosed(object sender, WindowEventArgs args)
    {
        await lease.CancelAsync();
        if (listening is not null) await listening;
        lease.Dispose();
        cloud?.Dispose();
        await App.ShutdownAsync();
    }
}

/// <summary>
/// SLT Cloud no SLT Player aberto sozinho: a sincronização automática segue em segundo plano,
/// com o andamento no ícone da área de notificação, quando o Launcher não está cuidando dela.
/// </summary>
internal sealed class CloudSyncTray : IDisposable
{
    private readonly CloudSyncTrayIcon tray;
    private long lastUpdate;

    public CloudSyncTray()
    {
        tray = new CloudSyncTrayIcon(
            BrandInfo.AssetPath("icon.ico"),
            onOpenCloudSync: OpenLauncher,
            onCancelSync: () => App.Services.CloudSync.CancelActiveSync());
        App.Services.CloudSync.ProgressChanged += OnProgress;
        App.Services.CloudSync.SyncCompleted += OnCompleted;
        _ = Task.Run(async () =>
        {
            try
            {
                await Task.Delay(TimeSpan.FromSeconds(4)).ConfigureAwait(false);
                await CloudSyncTurn.RunIfFreeAsync(() => App.Services.CloudSync.RunAutoBackupIfDueAsync()).ConfigureAwait(false);
            }
            catch { /* sem rede ou sem conta: tenta na próxima abertura */ }
        });
    }

    private void OnProgress(SmellsLikeTech.Converter.Infrastructure.CloudSync.WindowsSyncProgress p)
    {
        if (!p.IsActive) return;
        var now = Environment.TickCount64;
        if (now - lastUpdate < 450) return;
        lastUpdate = now;
        tray.UpdateProgress(p.TotalBytes > 0
            ? $"SLT Cloud — {p.Percent:0}% · {MediaInfo.FormatBytes(p.BytesTransferred)}/{MediaInfo.FormatBytes(p.TotalBytes)}"
            : $"SLT Cloud — {p.Phase}", active: true);
    }

    /// <summary>"Abrir SLT Cloud" no ícone abre o Launcher, onde fica a página do SLT Cloud.</summary>
    internal static void OpenLauncher()
    {
        if (string.IsNullOrEmpty(Environment.ProcessPath)) return;
        try { System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(Environment.ProcessPath) { UseShellExecute = false })?.Dispose(); }
        catch (Exception e) when (e is System.ComponentModel.Win32Exception or InvalidOperationException) { }
    }

    private void OnCompleted(SmellsLikeTech.Converter.Infrastructure.CloudSync.WindowsSyncCompletedEvent ev) => tray.Hide();

    public void Dispose()
    {
        if (App.IsReady)
        {
            App.Services.CloudSync.ProgressChanged -= OnProgress;
            App.Services.CloudSync.SyncCompleted -= OnCompleted;
        }
        tray.Dispose();
    }
}
