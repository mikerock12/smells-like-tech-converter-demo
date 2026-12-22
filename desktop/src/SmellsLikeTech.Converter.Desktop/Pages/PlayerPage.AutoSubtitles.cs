using System.Text.Json;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using SmellsLikeTech.Converter.Core.Abstractions;
using SmellsLikeTech.Converter.Core.Jobs;
using SmellsLikeTech.Converter.Core.Options;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Infrastructure.Storage;
using SmellsLikeTech.Converter.Engine.Speech;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>
/// Legenda automática do Player (o Whisper do Converter, no próprio computador, com cache pela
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
        asrModels = App.Services.Models.ListModels().Where(model => model.IsInstalled).ToList();
        AsrModel.ItemsSource = asrModels.Select(model => $"{Linguagem.T(model.DisplayName)} · {WhisperModelCatalog.TechnicalNameOf(model.Id)}").ToList();
        AsrModel.SelectedIndex = asrModels.Count == 0 ? -1 : Math.Max(0, asrModels.ToList().FindIndex(model => model.Id == "small"));
        AsrModel.IsEnabled = GenerateSubtitles.IsEnabled = asrModels.Count > 0 && asrWork is null;
        if (AsrLanguage.Items.Count == 0)
        {
            foreach (var (_, name) in AsrLanguages) AsrLanguage.Items.Add(Linguagem.T(name));
            AsrLanguage.SelectedIndex = 0;
            LoadSubtitleLook();
        }
    }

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
        var (slot, selected) = (Slot, generation);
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
                srt = await TranscribeAsync(file.Path, model, language, work.Token);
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
                SubtitleStatus.Text = error is InvalidDataException or InvalidOperationException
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
    private async Task<string> TranscribeAsync(string input, string model, string language, CancellationToken token)
    {
        var workspace = JobWorkspace.Create(App.Services.Paths.Temp, Guid.NewGuid());
        try
        {
            var job = new ConversionJob
            {
                InputPath = input,
                OutputDirectory = workspace.OutputDirectory,
                OutputBaseName = "legenda",
                Options = new TranscribeOptions { Model = model, Language = language, OutputFormat = "srt" }
            };
            var progress = new Progress<JobProgress>(value =>
            {
                if (value.Percent is not { } percent) return;
                AsrProgress.IsIndeterminate = false;
                AsrProgress.Value = percent * 100;
                SubtitleStatus.Text = $"{Linguagem.T("Transcrevendo")} {percent * 100:0}%"
                    + (value.Eta is { } eta ? $" · {Linguagem.T("faltam")} {eta:m\\:ss}" : "");
            });
            var result = await Task.Run(() => App.Services.Transcriber.ExecuteAsync(new EngineContext(job, workspace, progress), token), token);
            return await File.ReadAllTextAsync(result.OutputFiles[0], token);
        }
        finally { workspace.TryDelete(); }
    }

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
        SubtitleBottom.Margin = new Thickness(24, 0, 24, look.Lift);
    }
}
