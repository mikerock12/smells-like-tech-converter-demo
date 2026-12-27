using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Desktop.Services;
using Windows.Storage;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>
/// Janela do Player: tela cheia, configurações à mostra ou escondidas, passagem ao estúdio
/// e a lista de abertos recentemente, que substitui a reabertura automática do último arquivo.
/// </summary>
public sealed partial class PlayerPage
{
    private PlayerRecents? recents;
    private bool fullScreen;
    private Thickness normalPadding;

    private PlayerRecents Recents => recents ??= new(Path.Combine(App.Services.Paths.Root, "player"));

    /// <summary>
    /// O SLT Player aberto sozinho começa só com o arquivo e o transporte; as configurações
    /// aparecem pelo botão. Dentro do aplicativo completo elas continuam à mostra.
    /// </summary>
    internal void UseCompactLayout()
    {
        ShowSettings.IsChecked = false;
        ApplyChrome();
    }

    private void InitializeWindowChrome()
    {
        normalPadding = RootGrid.Padding;
        RootGrid.SizeChanged += (_, _) => ApplyChrome();
        RootGrid.LayoutUpdated += (_, _) => FitSettings();
        ShowRecents();
    }

    private void OnShowSettings(object sender, RoutedEventArgs args) => ApplyChrome();

    private void OnFullScreen(object sender, RoutedEventArgs args) => SetFullScreen(!fullScreen);

    internal void SetFullScreen(bool value)
    {
        if (App.MainWindow is not { } window) return;
        fullScreen = value;
        try
        {
            window.AppWindow.SetPresenter(value ? AppWindowPresenterKind.FullScreen : AppWindowPresenterKind.Default);
        }
        catch (Exception e) when (e is ArgumentException or InvalidOperationException or System.Runtime.InteropServices.COMException)
        {
            fullScreen = false;
        }
        // No aplicativo completo, a navegação e a barra de título também saem da frente.
        (window as MainWindow)?.SetPlayerFullScreen(fullScreen);
        ApplyChrome();
        ShowControls();
    }

    private void ApplyChrome()
    {
        var settings = ShowSettings.IsChecked == true && !fullScreen;
        // Linhas 0 e 1: cabeçalho e estado; 2: o palco; 3 a 7: controles e ajustes; coluna 1: fila.
        RootGrid.RowDefinitions[0].Height = fullScreen ? new GridLength(0) : GridLength.Auto;
        RootGrid.RowDefinitions[1].Height = fullScreen ? new GridLength(0) : GridLength.Auto;
        for (var row = 3; row < RootGrid.RowDefinitions.Count; row++)
            RootGrid.RowDefinitions[row].Height = settings ? GridLength.Auto : new GridLength(0);
        RootGrid.ColumnDefinitions[1].Width = settings ? new GridLength(210) : new GridLength(0);
        RootGrid.ColumnSpacing = settings ? 16 : 0;
        RootGrid.RowSpacing = fullScreen ? 0 : 12;
        RootGrid.Padding = fullScreen ? new Thickness(0) : normalPadding;
        StageBorder.CornerRadius = new CornerRadius(fullScreen ? 0 : 12);
        // Com os ajustes escondidos, o palco também ocupa o espaço que sobrava entre as linhas vazias.
        StageBorder.Margin = new Thickness(0, 0, 0, settings || fullScreen ? 0 : -RootGrid.RowSpacing * (RootGrid.RowDefinitions.Count - 3));
        // Na tela cheia a imagem ocupa a tela toda e é reenquadrada para caber inteira.
        ImageView.SetFullScreen(fullScreen);
        ExitFullScreen.Visibility = fullScreen ? Visibility.Visible : Visibility.Collapsed;
        var media = player is not null;
        // Na tela cheia a barra fica sobre o vídeo, que ocupa a tela inteira.
        Grid.SetRow(TransportBar, fullScreen ? 0 : 1);
        TransportBar.VerticalAlignment = fullScreen ? VerticalAlignment.Bottom : VerticalAlignment.Stretch;
        TransportBar.Opacity = fullScreen ? .92 : 1;
        TransportBar.SetFullScreen(fullScreen);
        AudioVisual.Margin = new Thickness(0, 0, 0, fullScreen ? 96 : 0);
        AdvancedAudioPanel.Visibility = advancedAudio is not null && !fullScreen ? Visibility.Visible : Visibility.Collapsed;
        PlaceSubtitles();
        FullScreenGlyph.Glyph = fullScreen ? "\uE73F" : "\uE740";
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetName(FullScreenButton, Linguagem.T(fullScreen ? "Sair da tela cheia" : "Tela cheia"));
        // Música e vídeo têm a tela cheia nos controles, ao lado da barra; a do cabeçalho fica para os demais.
        FullScreenButton.Visibility = media && !fullScreen ? Visibility.Collapsed : Visibility.Visible;
        ShowSettings.Content = Linguagem.T(ShowSettings.IsChecked == true ? "Esconder configurações" : "Mostrar configurações");
    }

    /// <summary>
    /// Com as configurações abertas, tudo cabe na janela: o palco guarda até 40% da altura e as legendas ficam com o
    /// resto, rolando no próprio painel. A conta usa a área visível, porque a grade cresce além dela quando não cabe.
    /// </summary>
    private void FitSettings()
    {
        var visible = Frame?.ActualHeight ?? 0;
        var rows = RootGrid.RowDefinitions;
        double stage = 0, panel = 320;
        if (visible > 0 && ShowSettings.IsChecked == true && !fullScreen)
        {
            var free = visible - RootGrid.Padding.Top - RootGrid.Padding.Bottom - RootGrid.RowSpacing * (rows.Count - 1);
            for (var row = 0; row < rows.Count; row++)
                if (row != 2 && row != 6) free -= rows[row].ActualHeight;
            var subtitles = SubtitlePanel.Visibility == Visibility.Visible ? 150 : 0;
            // O palco inclui a barra de controles e os ajustes do áudio avançado.
            var bars = Shown(TransportBar) + Shown(AdvancedAudioPanel);
            stage = Math.Clamp(free - subtitles, 120 + bars, Math.Clamp(visible * .4, 120, 320) + bars);
            panel = Math.Clamp(free - stage, 120, 420);
        }
        // Só muda o que saiu do lugar: este aviso chega a cada passada de layout.
        if (Math.Abs(rows[2].MinHeight - stage) > 1) rows[2].MinHeight = stage;
        if (Math.Abs(SubtitlePanel.MaxHeight - panel) > 1) SubtitlePanel.MaxHeight = panel;
    }

    // Um elemento escondido guarda a última altura que teve.
    private static double Shown(FrameworkElement element) => element.Visibility == Visibility.Visible ? element.ActualHeight : 0;

    /// <summary>"Editar no estúdio" leva o arquivo ao estúdio do seu tipo.</summary>
    private string? StudioKind()
    {
        if (activeFile is not { Path.Length: > 0 }) return null;
        if (EditMusic.Visibility == Visibility.Visible) return LaunchRequest.Music;
        if (EditImage.Visibility == Visibility.Visible) return LaunchRequest.Image;
        if (EditVideo.Visibility == Visibility.Visible) return LaunchRequest.Video;
        return null;
    }

    private void UpdateStudioButton()
    {
        var kind = StudioKind();
        ToStudio.Visibility = kind is null ? Visibility.Collapsed : Visibility.Visible;
        Dub.Visibility = kind is LaunchRequest.Video or LaunchRequest.Music ? Visibility.Visible : Visibility.Collapsed;
        ToStudio.Content = Linguagem.T(kind switch
        {
            LaunchRequest.Music => "Abrir na Criação Musical",
            LaunchRequest.Image => "Abrir no Editor de imagem",
            _ => "Abrir no Estúdio de Vídeo",
        });
    }

    private void OnToStudio(object sender, RoutedEventArgs args)
    {
        switch (StudioKind())
        {
            case LaunchRequest.Music: OnEditMusic(sender, args); break;
            case LaunchRequest.Image: EditVisual(false); break;
            case LaunchRequest.Video: EditVisual(true); break;
        }
    }

    /// <summary>
    /// No SLT Player aberto sozinho, o estúdio e a conversão ficam com o Launcher, em outro processo:
    /// o pedido segue pelo pipe se o aplicativo completo já estiver aberto.
    /// </summary>
    private bool SendToLauncher(string kind, string path)
    {
        if (App.MainWindow is MainWindow) return false;
        if (new LaunchRequest(kind, [path]).StartProcess())
            Status.Text = Linguagem.T("Abrindo no Smells Like Tech Converter…");
        else
            Status.Text = Linguagem.T("Não foi possível abrir o Smells Like Tech Converter.");
        return true;
    }

    private void RememberRecent(StorageFile file)
    {
        UpdateStudioButton();
        if (file.Path.Length == 0) return;
        var path = file.Path;
        _ = Task.Run(() => Recents.Add(path, DateTimeOffset.Now));
    }

    private void ShowRecents()
    {
        ToStudio.Visibility = Visibility.Collapsed;
        RecentsPanel.Visibility = Visibility.Visible;
        var list = Recents.List();
        RecentsList.ItemsSource = list.Select(r =>
        {
            var item = new TextBlock
            {
                Tag = r.Path,
                Text = $"{Icon(r.Kind)}  {r.Name}",
                Foreground = new Microsoft.UI.Xaml.Media.SolidColorBrush(Microsoft.UI.Colors.White),
                TextTrimming = TextTrimming.CharacterEllipsis,
            };
            ToolTipService.SetToolTip(item, r.Path);
            return item;
        }).ToList();
        RecentsEmpty.Visibility = list.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        ClearRecents.Visibility = list.Count == 0 ? Visibility.Collapsed : Visibility.Visible;
    }

    private static string Icon(string kind) => kind switch
    {
        "audio" => "♪",
        "video" => "▶",
        "image" => "▣",
        _ => "≡",
    };

    private async void OnRecentClick(object sender, ItemClickEventArgs args)
    {
        if (args.ClickedItem is not FrameworkElement { Tag: string path }) return;
        if (!File.Exists(path))
        {
            Status.Text = Linguagem.T("Não foi possível abrir o arquivo. Ele pode ter sido movido ou apagado.");
            Recents.Remove(path);
            ShowRecents();
            return;
        }
        await AddPathsAsync([path], fromPicker: true, play: true);
    }

    private void OnClearRecents(object sender, RoutedEventArgs args)
    {
        Recents.Clear();
        ShowRecents();
    }
}
