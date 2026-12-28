using System.Text.Json;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using SmellsLikeTech.Converter.Core.Player;
using Windows.Storage;
using Windows.Storage.Pickers;

namespace SmellsLikeTech.Converter.Desktop.Controls;

public sealed partial class PlayerTechnicalView : UserControl
{
    public Func<StorageFile, Task>? OpenFile { get; set; }
    public PlayerLocalMetrics? LocalMetrics { get; set; }
    private bool remoteBusy;

    public PlayerTechnicalView() => InitializeComponent();

    private void OnToggle(object sender, RoutedEventArgs args)
    {
        Panel.Visibility = Panel.Visibility == Visibility.Visible ? Visibility.Collapsed : Visibility.Visible;
        RefreshMetrics();
    }

    private void RefreshMetrics()
    {
        if (LocalMetrics is not { } metrics) return;
        Metrics.Text = $"{Linguagem.T("Métricas locais")}\n" +
            $"open_us: {metrics.OpenUs?.ToString() ?? "—"}\n" +
            $"last_seek_us: {metrics.LastSeekUs?.ToString() ?? "—"}\n" +
            $"dropped_frames: {(metrics.DroppedFramesKnown ? metrics.DroppedFrames.ToString() : Linguagem.T("não exposto"))}\n" +
            $"buffered_bytes: {metrics.BufferedBytes}\n" +
            $"estimated_memory_bytes: {metrics.EstimatedMemoryBytes}";
    }

    private void OnRefresh(object sender, RoutedEventArgs args) => RefreshMetrics();

    private async void OnOpenRemote(object sender, RoutedEventArgs args)
    {
        if (remoteBusy || OpenFile is null) return;
        remoteBusy = true;
        OpenRemote.IsEnabled = false;
        Error.Text = "";
        var temporary = Path.Combine(App.Services.Paths.Temp, "player-remoto", Guid.NewGuid().ToString("N"));
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(temporary)!);
            await PlayerRemoteSource.DownloadAsync(RemoteUrl.Text.Trim(), temporary);
            var file = await StorageFile.GetFileFromPathAsync(temporary);
            var name = PlayerRemoteSource.Validate(RemoteUrl.Text.Trim()).AbsolutePath.Split('/').LastOrDefault();
            if (!string.IsNullOrWhiteSpace(name)) await file.RenameAsync(name, NameCollisionOption.GenerateUniqueName);
            await OpenFile(file);
            RemoteUrl.Text = "";
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            Error.Text = error is PlayerRemoteException remote ? remote.Message : Linguagem.T("Não foi possível abrir a URL remota.");
            if (File.Exists(temporary)) File.Delete(temporary);
        }
        finally
        {
            remoteBusy = false;
            OpenRemote.IsEnabled = true;
        }
    }

    private void OnCapabilities(object sender, RoutedEventArgs args)
    {
        try
        {
            using var json = JsonDocument.Parse(PlayerProtocol.Capabilities(1, 2));
            Capabilities.Text = JsonSerializer.Serialize(json.RootElement, new JsonSerializerOptions { WriteIndented = true });
        }
        catch (Exception error) when (error is not OutOfMemoryException) { Error.Text = Linguagem.Andamento(error.Message); }
    }

    private async void OnExport(object sender, RoutedEventArgs args)
    {
        if (LocalMetrics is null || App.MainWindow is not { } window) return;
        var picker = new FileSavePicker { SuggestedFileName = "slt-player-diagnostico.json" };
        picker.FileTypeChoices.Add("JSON", [".json"]);
        WinRT.Interop.InitializeWithWindow.Initialize(picker, WinRT.Interop.WindowNative.GetWindowHandle(window));
        if (await picker.PickSaveFileAsync() is { } file)
            await FileIO.WriteTextAsync(file, LocalMetrics.Diagnostic());
    }
}
