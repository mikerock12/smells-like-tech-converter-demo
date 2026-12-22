using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Player;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>
/// Tradução local da legenda para português (OPUS-MT, no próprio computador). O tradutor é baixado
/// uma vez e conferido pelo SHA-256; a tradução abre na outra trilha, com os mesmos tempos.
/// </summary>
public sealed partial class PlayerPage
{
    private CancellationTokenSource? translationWork;

    private bool TranslationEnglish => TranslationSource.SelectedIndex <= 0;

    private void PrepareTranslation()
    {
        if (TranslationSource.Items.Count == 0)
        {
            TranslationSource.Items.Add(Linguagem.T("Inglês"));
            TranslationSource.Items.Add(Linguagem.T("Outro idioma (passa pelo inglês)"));
            TranslationSource.SelectedIndex = 0;
        }
        RefreshTranslation();
    }

    private void StopTranslation()
    {
        translationWork?.Cancel();
        translationWork = null;
    }

    private void RefreshTranslation()
    {
        if (TranslationSource is null) return;
        var busy = translationWork is not null;
        var installed = App.Services.Translation.IsInstalled(TranslationEnglish);
        TranslateSubtitle.Content = installed ? Linguagem.T("Traduzir para português")
            : $"{Linguagem.T("Baixar tradutor")} ({PlayerTranslation.DownloadBytes(TranslationEnglish) / 1_000_000} MB)";
        TranslateSubtitle.IsEnabled = !busy && (!installed || Current is { Cues.Count: > 0 });
        TranslationSource.IsEnabled = !busy;
        RemoveTranslator.Visibility = installed && !busy ? Visibility.Visible : Visibility.Collapsed;
        CancelTranslation.Visibility = TranslationProgress.Visibility = busy ? Visibility.Visible : Visibility.Collapsed;
    }

    private void OnTranslationSource(object sender, SelectionChangedEventArgs args) => RefreshTranslation();

    private void OnCancelTranslation(object sender, RoutedEventArgs args) => translationWork?.Cancel();

    private void OnRemoveTranslator(object sender, RoutedEventArgs args)
    {
        try { App.Services.Translation.Remove(); }
        catch (IOException) { SubtitleStatus.Text = Linguagem.T("Não foi possível remover o tradutor."); }
        RefreshTranslation();
    }

    private async void OnTranslateSubtitle(object sender, RoutedEventArgs args)
    {
        if (translationWork is not null) return;
        var english = TranslationEnglish;
        var translation = App.Services.Translation;
        using var work = new CancellationTokenSource();
        translationWork = work;
        TranslationProgress.Value = 0;
        RefreshTranslation();
        try
        {
            if (!translation.IsInstalled(english))
            {
                SubtitleStatus.Text = Linguagem.T("Baixando tradutor…");
                await translation.DownloadAsync(english, new Progress<double>(value => TranslationProgress.Value = value), work.Token);
                SubtitleStatus.Text = "";
                return;
            }
            if (Current is not { Cues.Count: > 0 } source) return;
            var slot = Slot;
            var cues = source.Cues.ToList();
            var progress = new Progress<PlayerTranslation.Progress>(value =>
            {
                TranslationProgress.Value = (value.Step + value.Done / (double)Math.Max(1, value.Total)) / value.Steps;
                SubtitleStatus.Text = $"{Linguagem.T("Traduzindo…")} {(value.Steps > 1 ? $"{value.Step + 1}/{value.Steps} · " : "")}{value.Done}/{value.Total}";
            });
            var result = await Task.Run(() => translation.Translate(cues, english, progress, work.Token), work.Token);
            if (translationWork != work) return;
            var target = 1 - slot;
            var name = Path.GetFileNameWithoutExtension(source.Name.Split(" · ")[0]);
            subtitles[target] = new SubtitleState
            {
                Name = $"{name} · português{(english ? "" : " (via inglês)")}",
                Cues = [.. result],
                Timing = source.Timing,
                Translated = true,
            };
            SubtitleSlot.SelectedIndex = target;
            RefreshSubtitleEditor();
            UpdateSubtitleOverlay();
            SubtitleStatus.Text = Linguagem.T("A tradução abriu na outra trilha de legenda.");
        }
        catch (OperationCanceledException)
        {
            SubtitleStatus.Text = Linguagem.T("Tradução cancelada.");
        }
        catch (ConversionException error)
        {
            SubtitleStatus.Text = Linguagem.T(error.Message);
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            SubtitleStatus.Text = Linguagem.T(error is HttpRequestException ? "Não foi possível baixar o tradutor. Confira a conexão e tente de novo."
                : "Não foi possível traduzir a legenda.");
        }
        finally
        {
            if (translationWork == work) translationWork = null;
            RefreshTranslation();
        }
    }
}
