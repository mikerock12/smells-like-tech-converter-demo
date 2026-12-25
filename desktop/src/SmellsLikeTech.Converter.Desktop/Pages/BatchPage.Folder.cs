using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Abstractions;
using SmellsLikeTech.Converter.Core.Batch;
using SmellsLikeTech.Converter.Core.Media;
using SmellsLikeTech.Converter.Core.Operations;
using SmellsLikeTech.Converter.Desktop.Controls;
using SmellsLikeTech.Converter.Desktop.Services;
using SmellsLikeTech.Converter.Infrastructure.Remote;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>Pastas inteiras no lote, o volume igual das músicas e a conversão na VPS ou no Colab.</summary>
public sealed partial class BatchPage
{
    /// <summary>Pedido de quem chega pelo cartão "Mesmo volume" da tela inicial.</summary>
    internal static bool AskForMusicFolder { get; set; }

    /// <summary>Subpasta de cada arquivo dentro da saída, para a pasta sair com a mesma arrumação.</summary>
    private readonly Dictionary<string, string> places = new(StringComparer.OrdinalIgnoreCase);

    private async void OnPickFolder(object sender, RoutedEventArgs e) => await PickFolderAsync(sameVolume: false);

    private async void OnSameVolume(object sender, RoutedEventArgs e) => await PickFolderAsync(sameVolume: true);

    private async Task PickFolderAsync(bool sameVolume)
    {
        try
        {
            if (FileDialogs.PickInputFolder(App.MainWindow, sameVolume) is { } folder) await AddFolderAsync(folder, sameVolume);
        }
        catch (Exception exception)
        {
            App.Services.Log.Error("folder_picker_failed", Linguagem.T("Não foi possível abrir a pasta."), exception);
            ShowStatus(Linguagem.T("Não foi possível abrir a pasta."), InfoBarSeverity.Error);
        }
    }

    internal async Task AddFolderAsync(string folder, bool sameVolume)
    {
        var found = await Task.Run(() => BatchFolder.Files(folder, onlyAudio: sameVolume));
        if (found.Count == 0)
        {
            ShowStatus(Linguagem.T(sameVolume ? "Nenhuma música foi encontrada nesta pasta." : "Nenhum arquivo aceito foi encontrado nesta pasta."), InfoBarSeverity.Warning);
            return;
        }
        foreach (var path in found) places[path] = BatchFolder.RelativeOutput(folder, path, sameVolume);
        if (sameVolume)
        {
            // Só as músicas desta pasta: o ajuste é o mesmo para todas.
            files.Clear();
            Rebuild();
            outputDirectory = BatchFolder.OutputBeside(folder);
        }
        OutputFolderText.Text = outputDirectory;
        await AddAsync(found);
        if (!sameVolume) return;
        foreach (var card in cards) card.Choose(OperationIds.AudioNormalize);
        ShowStatus(Linguagem.T("As músicas vão para a pasta “{0}”. As originais não mudam.", Path.Combine(outputDirectory, BatchFolder.RelativeOutput(folder, Path.Combine(folder, "x"), true))), InfoBarSeverity.Informational);
    }

    private string DirectoryFor(string path) =>
        places.TryGetValue(path, out var place) ? Path.Combine(CurrentOutput, place) : CurrentOutput;

    private string CurrentOutput => string.IsNullOrWhiteSpace(outputDirectory) ? App.Services.OutputDirectory : outputDirectory;

    // ------------------------------------------------------------ VPS ou Colab

    private void RefreshRemote()
    {
        if (App.Services.Remote is not { } motor || !files.Any(f => f.Kind is MediaKind.Video or MediaKind.Audio))
        {
            RemotePanel.Visibility = Visibility.Collapsed;
            return;
        }
        RemotePanel.Visibility = Visibility.Visible;
        var colab = motor.Settings.Kind == RemoteKind.Colab;
        RemoteSwitch.OnContent = RemoteSwitch.OffContent = Linguagem.T(colab ? "Converter vídeos e músicas no meu Colab" : "Converter vídeos e músicas na minha VPS");
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(RemoteSwitch, (string)RemoteSwitch.OnContent);
        RemoteSwitch.IsEnabled = motor.Configured;
        RemoteLink.Visibility = motor.Configured ? Visibility.Collapsed : Visibility.Visible;
        if (!motor.Configured) RemoteSwitch.IsOn = false;
        RemoteText.Text = !motor.Configured ? Linguagem.T("Para usar uma máquina mais rápida, conecte a sua VPS ou o seu Colab nas Configurações.")
            : !RemoteSwitch.IsOn ? Linguagem.T("Desligado: tudo é convertido neste computador.")
            : string.Join(" ", new[]
            {
                Linguagem.T("Vão pela sua internet {0}, e o resultado volta por ela.", MediaInfo.FormatBytes(files.Where(f => f.Kind is MediaKind.Video or MediaKind.Audio).Sum(f => f.SizeBytes))),
                Linguagem.T(colab ? "Nos nossos testes, vídeos em H.265 levaram metade do tempo de um computador de 4 núcleos, mas o arquivo saiu 2 a 3 vezes maior, com um pouco mais de qualidade." : "Compensa em vídeos longos, quando a VPS tem placa NVIDIA ou mais processadores que este computador."),
                Linguagem.T("Músicas terminam antes aqui, porque o envio demora mais que a conversão."),
                Linguagem.T(colab ? "AV1 e VP9 são lentos no Colab. Imagens e documentos continuam neste computador." : "Imagens e documentos continuam neste computador."),
            });
    }

    private void OnRemoteToggled(object sender, RoutedEventArgs e) => RefreshRemote();

    private void OnRemoteChanged() => DispatcherQueue.TryEnqueue(RefreshRemote);

    private void OnRemoteSettings(object sender, RoutedEventArgs e) => (App.MainWindow as MainWindow)?.OpenSettings();

    /// <summary>Com a chave ligada e o Colab parado, liga a máquina antes, com a confirmação do gasto.</summary>
    private async Task<bool> RemoteReadyAsync()
    {
        if (App.Services.Remote is not { } motor || motor.Settings.Kind != RemoteKind.Colab || motor.Connected || motor.Status.Colab.Lease.Open) return true;
        ConvertButton.IsEnabled = false;
        try
        {
            ShowStatus(Linguagem.T("Ligando a máquina do Colab. Isso leva alguns minutos."), InfoBarSeverity.Informational);
            if (await ColabStart.AskAndStartAsync(motor, XamlRoot, CancellationToken.None)) return true;
            StatusBar.IsOpen = false;
            return false;
        }
        catch (Exception e) when (e is ConversionException or IOException or HttpRequestException or TimeoutException or OperationCanceledException or UnauthorizedAccessException or InvalidOperationException or System.ComponentModel.Win32Exception)
        {
            App.Services.Log.Error("batch_colab", e.Message, e);
            ShowStatus(Linguagem.T(e.Message), InfoBarSeverity.Error);
            return false;
        }
        finally { ConvertButton.IsEnabled = true; }
    }
}
