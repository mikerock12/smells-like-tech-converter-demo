using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Jobs;
using SmellsLikeTech.Converter.Core.Operations;
using SmellsLikeTech.Converter.Core.Options;
using SmellsLikeTech.Converter.Desktop.Controls;

namespace SmellsLikeTech.Converter.Desktop.Services;

/// <summary>Pede as escolhas da dublagem de um arquivo e põe o trabalho na fila, que segue em segundo plano.</summary>
internal static class DubbingDialog
{
    /// <summary>Devolve o trabalho criado, ou null se a pessoa desistiu.</summary>
    public static async Task<Guid?> ShowAsync(XamlRoot root, string path)
    {
        Core.Media.MediaInfo info;
        try { info = await App.Services.Inspector.InspectAsync(path, CancellationToken.None); }
        catch (Exception e) when (e is ConversionException or IOException or UnauthorizedAccessException)
        {
            await new ContentDialog { Title = Linguagem.T("Dublar"), Content = Linguagem.T(e.Message), CloseButtonText = Linguagem.T("Fechar"), XamlRoot = root }.ShowAsync();
            return null;
        }
        var start = (DubbingOptions)OperationCatalog.Find(OperationIds.VideoDub)!.DefaultOptions(info);
        var editor = new DubbingEditor();
        editor.Load(start, info);
        var dialog = new ContentDialog
        {
            Title = Linguagem.T("Dublar para outro idioma"), XamlRoot = root,
            Content = new ScrollViewer { Content = editor, MaxHeight = 520, Padding = new Thickness(0, 0, 16, 0) },
            PrimaryButtonText = Linguagem.T("Dublar"), CloseButtonText = Linguagem.T("Cancelar"), DefaultButton = ContentDialogButton.Primary,
        };
        dialog.Resources["ContentDialogMaxWidth"] = 760.0;
        if (await dialog.ShowAsync() != ContentDialogResult.Primary) return null;
        var options = editor.Options(start.OutputFormat);
        options.Validate();
        var job = new ConversionJob
        {
            Options = options, InputPath = path, Input = info,
            OutputDirectory = App.Services.OutputDirectory, OutputBaseName = $"{SafeFileName.FromPath(path)}-{options.Language}",
        };
        App.Services.Queue.Enqueue(job);
        return job.Id;
    }
}
