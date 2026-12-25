using Microsoft.UI.Xaml.Controls;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Jobs;

namespace SmellsLikeTech.Converter.Desktop.Pages;

public sealed partial class StudioPage
{
    /// <summary>Dubla o arquivo do clipe em segundo plano e, ao terminar, troca o clipe pela versão dublada (Desfazer volta).</summary>
    private async Task DubClipAsync(string clipId)
    {
        if (App.MainWindow is not MainWindow window || project is null) return;
        var original = Find(clipId).File;
        try
        {
            if (await window.DubAsync(original) is not { } id) return;
            ShowStatus(Linguagem.T("Dublando em segundo plano: pode continuar editando. O clipe é trocado quando a dublagem ficar pronta."), InfoBarSeverity.Informational);
            void Watch(object? _, JobSnapshot job)
            {
                if (job.Id != id || job.Status is not (JobStatus.Completed or JobStatus.Failed or JobStatus.Cancelled)) return;
                App.Services.Queue.JobChanged -= Watch;
                DispatcherQueue.TryEnqueue(async () => await UseDubbedAsync(job, original));
            }
            App.Services.Queue.JobChanged += Watch;
        }
        catch (ConversionException e) { ShowStatus(Linguagem.T(e.Message), InfoBarSeverity.Warning); }
    }

    private async Task UseDubbedAsync(JobSnapshot job, string original)
    {
        if (!IsLoaded || project is null) return;
        if (job.Status != JobStatus.Completed || job.OutputFiles is not [{ } output, ..])
        {
            if (job.Status == JobStatus.Failed) ShowStatus(Linguagem.T(job.ErrorMessage ?? "A dublagem parou"), InfoBarSeverity.Error);
            return;
        }
        try
        {
            infos[output] = await App.Services.Inspector.InspectAsync(output, CancellationToken.None);
            if (project is null || project.Clips.All(c => c.File != original)) return;
            ChangeAndRefresh(p => p with { Clips = [.. p.Clips.Select(c => c.File == original ? c with { File = output } : c)] });
            ShowStatus(Linguagem.T("Clipe dublado. Use Desfazer para voltar ao áudio original."), InfoBarSeverity.Success);
        }
        catch (Exception e) when (e is ConversionException or IOException or UnauthorizedAccessException) { ShowStatus(Linguagem.T(e.Message), InfoBarSeverity.Error); }
    }
}
