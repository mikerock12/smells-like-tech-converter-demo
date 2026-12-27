using System.Text.Json;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Abstractions;
using SmellsLikeTech.Converter.Core.Jobs;
using SmellsLikeTech.Converter.Core.Options;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Desktop.Services;
using SmellsLikeTech.Converter.Infrastructure.Storage;
using SmellsLikeTech.Converter.Engine.Speech;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>
/// Legenda automática do Player (o Whisper do Converter, neste computador ou na VPS/Colab do cliente, com cache pela
/// impressão digital do arquivo) e aparência das legendas sobrepostas ao vídeo.
/// </summary>
public sealed partial class PlayerPage
{
    private static readonly (string Id, string Name)[] AsrLanguages =
        [("pt", "Português"), ("en", "Inglês"), ("es", "Espanhol"), ("auto", "Detectar")];

    private static readonly Windows.UI.Color[] SubtitleColors =
    [
        Microsoft.UI.Colors.White,
        Windows.UI.Color.FromArgb(255, 255, 235, 59),
        Windows.UI.Color.FromArgb(255, 128, 222, 234),
        Windows.UI.Color.FromArgb(255, 165, 214, 167)
    ];

    private sealed record SubtitleLook(double Size = 22, int Color = 0, double Background = 60, double Lift = 96);

    private IReadOnlyList<SpeechModel> asrModels = [];
    private CancellationTokenSource? asrWork;
    private bool loadingLook;

    private static string LookPath => Path.Combine(App.Services.Paths.Root, "player-legendas.json");

    private void PrepareAutoSubtitles()
    {
        PrepareMachine();
        FillAsrModels();
        if (AsrLanguage.Items.Count == 0)
        {
            foreach (var (_, name) in AsrLanguages) AsrLanguage.Items.Add(Linguagem.T(name));
            AsrLanguage.SelectedIndex = 0;
            LoadSubtitleLook();
        }
    }

    /// <summary>Neste computador, os modelos baixados; na máquina do cliente, todos (ela baixa o dela).</summary>
    private void FillAsrModels()
    {
        var chosen = AsrModel.SelectedIndex >= 0 && AsrModel.SelectedIndex < asrModels.Count ? asrModels[AsrModel.SelectedIndex].Id : null;
        var remote = OnMachine;
        if (remote != filledForMachine) (chosen, filledForMachine) = (null, remote);
        asrModels = App.Services.Models.ListModels().Where(model => remote || model.IsInstalled).ToList();
        AsrModel.ItemsSource = asrModels.Select(model => $"{Linguagem.T(model.DisplayName)} · {WhisperModelCatalog.TechnicalNameOf(model.Id)}").ToList();
        AsrModel.SelectedIndex = asrModels.Count == 0 ? -1 : Math.Max(0, asrModels.ToList().FindIndex(model => model.Id == (chosen ?? (remote ? "large" : "small"))));
        AsrModel.IsEnabled = GenerateSubtitles.IsEnabled = asrModels.Count > 0 && asrWork is null;
    }

    private bool filledForMachine;

    private void StopAutoSubtitles()
    {
        asrWork?.Cancel();
        asrWork = null;
    }

    private void OnCancelSubtitles(object sender, RoutedEventArgs args) => asrWork?.Cancel();

    private async void OnGenerateSubtitles(object sender, RoutedEventArgs args)
    {
        if (activeFile is not { Path.Length: > 0 } file || AsrModel.SelectedIndex < 0 || AsrModel.SelectedIndex >= asrModels.Count) return;
        var model = asrModels[AsrModel.SelectedIndex].Id;
        var language = AsrLanguages[Math.Max(0, AsrLanguage.SelectedIndex)].Id;
        var (slot, selected, remote) = (Slot, generation, OnMachine);
        var work = asrWork = new CancellationTokenSource();
        GenerateSubtitles.IsEnabled = false;
        CancelSubtitles.Visibility = AsrProgress.Visibility = Visibility.Visible;
        AsrProgress.IsIndeterminate = true;
        SubtitleStatus.Text = Linguagem.T("Transcrevendo");
        var name = $"{file.DisplayName} · {Linguagem.T("Legenda automática")}";
        try
        {
            var key = await Task.Run(() => PlayerAsrCache.Fingerprint(file.Path, model, language), work.Token);
            var srt = App.Services.AsrCache.Find(key);
            var fromCache = srt is not null;
            if (srt is null)
            {
                srt = await TranscribeAsync(file.Path, model, language, remote, work.Token);
                App.Services.AsrCache.Store(key, srt);
            }
            if (selected != generation) return;
            LoadSubtitle(slot, await Task.Run(() => PlayerSubtitles.Read(name + ".srt", System.Text.Encoding.UTF8.GetBytes(srt))));
            SubtitleStatus.Text = Linguagem.T(fromCache ? "Legenda automática carregada do cache" : "Legenda automática pronta");
        }
        catch (OperationCanceledException)
        {
            if (selected == generation) SubtitleStatus.Text = Linguagem.T("Legenda automática cancelada");
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            if (selected == generation)
            {
                SubtitleStatus.Text = error is InvalidDataException or InvalidOperationException or ConversionException
                    ? Linguagem.T(error.Message)
                    : Linguagem.T("Não foi possível gerar a legenda automática.");
            }
        }
        finally
        {
            if (ReferenceEquals(asrWork, work)) asrWork = null;
            work.Dispose();
            CancelSubtitles.Visibility = AsrProgress.Visibility = Visibility.Collapsed;
            GenerateSubtitles.IsEnabled = asrModels.Count > 0;
        }
    }

    /// <summary>Roda o Whisper num workspace temporário e devolve o SRT; o vídeo não é alterado.</summary>
    private Task<string> TranscribeAsync(string input, string model, string language, bool remote, CancellationToken token)
    {
        var progress = new Progress<(string? Text, double? Percent)>(value =>
        {
            if (asrWork is null) return;
            if (value.Percent is { } percent)
            {
                AsrProgress.IsIndeterminate = false;
                AsrProgress.Value = percent * 100;
            }
            SubtitleStatus.Text = (value.Text is { Length: > 0 } text ? text : Linguagem.T("Transcrevendo")) + (value.Percent is { } part ? $" · {part * 100:0}%" : "");
        });
        // No Player avulso quem fala com a máquina é o aplicativo completo.
        return remote && App.Services.Remote is null
            ? TranscriptionPipe.RunAsync(input, model, language, progress, token)
            : TranscribeWithAppAsync(input, model, language, remote, progress, token);
    }

    private static async Task<string> TranscribeWithAppAsync(string input, string model, string language, bool remote,
        IProgress<(string? Text, double? Percent)> show, CancellationToken token)
    {
        var workspace = JobWorkspace.Create(App.Services.Paths.Temp, Guid.NewGuid());
        try
        {
            var job = new ConversionJob
            {
                InputPath = input,
                OutputDirectory = workspace.OutputDirectory,
                OutputBaseName = "legenda",
                Options = new TranscribeOptions { Model = model, Language = language, OutputFormat = "srt", Remote = remote }
            };
            var progress = new Progress<JobProgress>(value => show.Report((value.Message, value.Percent)));
            var result = await Task.Run(() => App.Services.Transcriber.ExecuteAsync(new EngineContext(job, workspace, progress), token), token);
            return await File.ReadAllTextAsync(result.OutputFiles[0], token);
        }
        finally { workspace.TryDelete(); }
    }

    // ---------------------------------------------------------------- VPS ou Colab

    private readonly CheckBox machineUse = new();
    private readonly TextBlock machineText = new() { FontSize = 12, TextWrapping = TextWrapping.Wrap };
    private TranscriptionPipe.Machine? machine;
    private bool machineReady;

    /// <summary>A legenda vai para a máquina do cliente: pela chave do aplicativo ou pela caixa do Player avulso.</summary>
    private bool OnMachine => App.Services.Remote is { } motor ? motor.Enabled : machine is { Configured: true } && machineUse.IsChecked == true;

    private void PrepareMachine()
    {
        if (machineReady)
        {
            if (App.Services.Remote is null) _ = RefreshMachineAsync();
            return;
        }
        machineReady = true;
        if (Controls.RemoteMotorToggle.Create(FillAsrModels) is { } toggle)
        {
            AsrMachine.Children.Add(toggle);
            return;
        }
        var open = new HyperlinkButton { Content = Linguagem.T("Abrir o Smells Like Tech Converter"), Padding = new Thickness(0) };
        open.Click += async (_, _) =>
        {
            CloudSyncTray.OpenLauncher();
            // O aplicativo leva alguns segundos para abrir e responder.
            for (var i = 0; i < 20 && machine is null; i++)
            {
                await Task.Delay(1500);
                await RefreshMachineAsync();
            }
        };
        machineUse.Click += (_, _) => FillAsrModels();
        AsrMachine.Children.Add(machineUse);
        AsrMachine.Children.Add(machineText);
        AsrMachine.Children.Add(open);
        // Ligar o Colab no aplicativo completo aparece aqui sem reabrir o vídeo.
        var watch = DispatcherQueue.CreateTimer();
        watch.Interval = TimeSpan.FromSeconds(5);
        watch.Tick += async (_, _) => await RefreshMachineAsync();
        AsrMachine.Loaded += (_, _) => watch.Start();
        AsrMachine.Unloaded += (_, _) => watch.Stop();
        if (AsrMachine.IsLoaded) watch.Start();
        _ = RefreshMachineAsync();
    }

    private async Task RefreshMachineAsync()
    {
        var found = await TranscriptionPipe.StatusAsync(CancellationToken.None);
        Guard(() => ShowMachine(found));
    }

    private void ShowMachine(TranscriptionPipe.Machine? found)
    {
        var known = machine;
        machine = found;
        machineUse.Content = Linguagem.T(machine?.Motor == "VPS" ? "Transcrever na minha VPS" : "Transcrever no meu Colab");
        machineUse.IsEnabled = machine is { Configured: true };
        if (known is null && machine is { Enabled: true, Configured: true }) machineUse.IsChecked = true;
        machineText.Text = machine switch
        {
            null => Linguagem.T("Para usar a sua VPS ou o Colab, abra o Smells Like Tech Converter e conecte a máquina em Configurações → Motor remoto."),
            { Configured: false } => Linguagem.T("Conecte uma VPS ou o Colab no Smells Like Tech Converter, em Configurações → Motor remoto."),
            { Connected: true } => $"{Linguagem.T(machine.Motor == "VPS" ? "VPS conectada" : "Colab conectado")} · {machine.Label}",
            { Motor: "VPS" } => Linguagem.T("A VPS conecta sozinha quando o trabalho começar."),
            _ => Linguagem.T("A máquina do Colab está desligada. Ligue no Smells Like Tech Converter antes de começar."),
        };
        if (asrWork is null && OnMachine != filledForMachine) FillAsrModels();
    }

    /// <summary>No aplicativo completo: atende o Player avulso com o motor remoto daqui.</summary>
    internal static Task ServeRemoteTranscriptionsAsync(CancellationToken stop) => TranscriptionPipe.ListenAsync(
        () => App.Services.Remote is { } motor
            ? new TranscriptionPipe.Machine(motor.Name, motor.Enabled, motor.Configured, motor.Connected, motor.Status.Machine?.Label ?? "")
            : null,
        (request, progress, token) => TranscribeWithAppAsync(request.Path, request.Model, request.Language, remote: true, progress, token), stop);

    private void LoadSubtitleLook()
    {
        var look = new SubtitleLook();
        try
        {
            if (File.Exists(LookPath)) look = JsonSerializer.Deserialize<SubtitleLook>(File.ReadAllText(LookPath)) ?? look;
        }
        catch (Exception error) when (error is IOException or JsonException or UnauthorizedAccessException) { }
        loadingLook = true;
        SubtitleSize.Value = Math.Clamp(look.Size, 12, 48);
        SubtitleColor.SelectedIndex = Math.Clamp(look.Color, 0, SubtitleColors.Length - 1);
        SubtitleBackground.Value = Math.Clamp(look.Background, 0, 100);
        SubtitleLift.Value = Math.Clamp(look.Lift, 0, 400);
        loadingLook = false;
        ApplySubtitleLook();
    }

    private void OnSubtitleStyle(object sender, object args)
    {
        if (loadingLook) return;
        ApplySubtitleLook();
        try
        {
            File.WriteAllText(LookPath, JsonSerializer.Serialize(CurrentLook()));
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
    }

    private SubtitleLook CurrentLook() => new(
        double.IsNaN(SubtitleSize.Value) ? 22 : SubtitleSize.Value,
        Math.Max(0, SubtitleColor.SelectedIndex),
        double.IsNaN(SubtitleBackground.Value) ? 60 : SubtitleBackground.Value,
        double.IsNaN(SubtitleLift.Value) ? 96 : SubtitleLift.Value);

    /// <summary>Tamanho, cor, fundo e distância valem para as duas trilhas; a 2 fica um pouco menor, em cima.</summary>
    private void ApplySubtitleLook()
    {
        var look = CurrentLook();
        var foreground = new SolidColorBrush(SubtitleColors[Math.Clamp(look.Color, 0, SubtitleColors.Length - 1)]);
        var background = new SolidColorBrush(Windows.UI.Color.FromArgb((byte)Math.Round(look.Background * 2.55), 0, 0, 0));
        SubtitleBottomText.FontSize = look.Size;
        SubtitleTopText.FontSize = Math.Max(12, look.Size - 2);
        SubtitleBottomText.Foreground = SubtitleTopText.Foreground = foreground;
        SubtitleBottom.Background = SubtitleTop.Background = background;
        PlaceSubtitles();
    }

    /// <summary>A distância escolhida vale na tela cheia, onde a barra fica sobre o vídeo; na janela ela já está fora do palco.</summary>
    private void PlaceSubtitles() =>
        SubtitleBottom.Margin = new Thickness(24, 0, 24, fullScreen ? CurrentLook().Lift : Math.Max(12, CurrentLook().Lift - 72));
}
