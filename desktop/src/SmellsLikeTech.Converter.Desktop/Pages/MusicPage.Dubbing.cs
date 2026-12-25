using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Jobs;
using SmellsLikeTech.Converter.Core.Music;
using SmellsLikeTech.Converter.Core.Operations;
using SmellsLikeTech.Converter.Core.Options;
using SmellsLikeTech.Converter.Desktop.Controls;
using SmellsLikeTech.Converter.Desktop.Services;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>
/// Dublagem de um clipe (experimental). O trabalho vai para a fila do aplicativo, que segue em segundo
/// plano e avisa na área de notificação: dá para continuar editando, trocar de tela ou de projeto.
/// </summary>
public sealed partial class MusicPage
{
    private sealed record Dub(string Project, string Clip);

    /// <summary>As dublagens que ainda não entraram no projeto delas. Vale entre visitas à página.</summary>
    private static readonly Dictionary<Guid, Dub> dubs = [];
    private static DubbingOptions dubChoice = new() { OutputFormat = "wav" };
    private ProgressBar? dubProgress;
    private TextBlock? dubStage;
    private Button? dubCancel;

    private UIElement DubbingView()
    {
        var panel = new StackPanel { Spacing = 12, MaxWidth = 900, HorizontalAlignment = HorizontalAlignment.Left };
        panel.Children.Add(Label(Linguagem.T("Feita para podcasts, entrevistas e narrações: traduz as falas e cria as vozes, com a trilha original. A dublagem entra numa faixa nova e o clipe original fica mudo.")));
        var clips = project!.Tracks.SelectMany(t => t.Clips.Where(c => !c.Mute).Select(c => (Track: t, Clip: c))).ToList();
        if (clips.Count == 0)
        {
            panel.Children.Add(Label(Linguagem.T("Importe ou grave um áudio para dublar.")));
            return panel;
        }
        var source = new ComboBox { Header = Linguagem.T("Clipe"), MinWidth = 320, ItemsSource = clips.Select(c => $"{c.Track.Name} · {c.Clip.Name ?? Linguagem.T("Clipe")}").ToList(),
            SelectedIndex = Math.Max(0, clips.FindIndex(c => c.Clip.Id == selectedClip)) };
        var editor = new DubbingEditor();
        var hz = (double)project.SampleRate;
        void Load()
        {
            var media = project?.Media.FirstOrDefault(m => m.Id == clips[Math.Max(0, source.SelectedIndex)].Clip.Media);
            editor.LoadAudio(dubChoice, (media?.Frames ?? 0) / hz);
        }
        Load();
        source.SelectionChanged += (_, _) => { dubChoice = editor.Options("wav"); Load(); };
        editor.Unloaded += (_, _) => dubChoice = editor.Options("wav");
        var run = new Button { Content = Linguagem.T("Dublar"), Style = (Style)Application.Current.Resources["AccentButtonStyle"] };
        AutomationProperties.SetName(run, Linguagem.T("Dublar o clipe para outro idioma"));
        run.Click += async (_, _) =>
        {
            if (project is null) return;
            run.IsEnabled = false;
            try
            {
                var (track, clip) = clips[Math.Max(0, source.SelectedIndex)];
                var input = Library.MediaPath(project.Id, clip.Media);
                var options = editor.Options("wav");
                options.Validate();
                var job = new ConversionJob
                {
                    Options = options, InputPath = input, Input = await App.Services.Inspector.InspectAsync(input, CancellationToken.None),
                    OutputDirectory = App.Services.OutputDirectory, OutputBaseName = $"{SafeFileName.Sanitize(clip.Name ?? track.Name)}-{options.Language}",
                };
                dubs[job.Id] = new(project.Id, clip.Id);
                App.Services.Queue.Enqueue(job);
                Status(Linguagem.T("Dublando em segundo plano: pode continuar editando. A faixa dublada aparece quando ficar pronta."), InfoBarSeverity.Informational);
            }
            catch (Exception e) when (e is ConversionException or IOException or UnauthorizedAccessException) { Status(Linguagem.T(e.Message), InfoBarSeverity.Error); }
            finally { run.IsEnabled = true; }
        };
        dubProgress = new ProgressBar { Minimum = 0, Maximum = 1, Visibility = Visibility.Collapsed };
        dubStage = Label("");
        dubCancel = new Button { Content = Linguagem.T("Cancelar a dublagem"), Visibility = Visibility.Collapsed };
        dubCancel.Click += (_, _) =>
        {
            foreach (var id in dubs.Where(d => d.Value.Project == project?.Id).Select(d => d.Key).ToList()) App.Services.Queue.Cancel(id);
        };
        panel.Children.Add(source);
        panel.Children.Add(editor);
        panel.Children.Add(new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, Children = { run, dubCancel } });
        panel.Children.Add(dubProgress);
        panel.Children.Add(dubStage);
        return panel;
    }

    private void WatchDubs(bool on)
    {
        App.Services.Queue.JobChanged -= OnDubChanged;
        if (on) App.Services.Queue.JobChanged += OnDubChanged;
    }

    /// <summary>Traz para o projeto aberto o que terminou enquanto ele estava fechado.</summary>
    private void ClaimDubs()
    {
        foreach (var job in App.Services.Queue.Snapshot().Where(j => dubs.TryGetValue(j.Id, out var d) && d.Project == project?.Id).ToList()) OnDubChanged(this, job);
    }

    private void OnDubChanged(object? sender, JobSnapshot job)
    {
        if (!dubs.ContainsKey(job.Id)) return;
        DispatcherQueue.TryEnqueue(async () =>
        {
            if (!dubs.TryGetValue(job.Id, out var dub) || project?.Id != dub.Project) return;
            var over = job.Status is JobStatus.Completed or JobStatus.Failed or JobStatus.Cancelled;
            if (dubProgress is not null && dubStage is not null && dubCancel is not null)
            {
                dubProgress.Visibility = dubCancel.Visibility = over ? Visibility.Collapsed : Visibility.Visible;
                dubProgress.Value = job.Progress ?? 0;
                dubStage.Text = over ? "" : $"{Linguagem.Andamento(job.Message ?? "Dublando")} · {job.Progress ?? 0:P0}{(job.Eta is { } eta ? $" · {(eta.TotalHours >= 1 ? eta.ToString(@"h\:mm\:ss") : eta.ToString(@"m\:ss"))}" : "")}";
            }
            if (!over) return;
            dubs.Remove(job.Id);
            if (job.Status == JobStatus.Failed) Status(Linguagem.T(job.ErrorMessage ?? "A dublagem parou"), InfoBarSeverity.Error);
            if (job.Status == JobStatus.Completed && job.OutputFiles is [{ } output, ..]) await UseDubbedAsync(dub, output);
        });
    }

    private async Task UseDubbedAsync(Dub dub, string output)
    {
        try
        {
            var open = project!;
            if (!open.Tracks.Any(t => t.Clips.Any(c => c.Id == dub.Clip)))
            {
                Status(Linguagem.T("O clipe não está mais no projeto. O áudio dublado ficou na pasta de saída."), InfoBarSeverity.Informational);
                return;
            }
            var mediaId = NewId("dublada");
            var (frames, channels) = await Tools.ImportAsync(output, Library.MediaPath(open.Id, mediaId), open.SampleRate, CancellationToken.None);
            if (project?.Id != dub.Project) return;
            MusicMedia? media = null;
            Edit(p =>
            {
                var at = p.Tracks.FindIndex(t => t.Clips.Any(c => c.Id == dub.Clip));
                if (at < 0) return;
                var original = p.Tracks[at].Clips.First(c => c.Id == dub.Clip);
                media = new MusicMedia { Id = mediaId, Name = Path.GetFileName(output), SampleRate = p.SampleRate, Channels = channels, Frames = frames, Origin = original.Media };
                p.Media.Add(media);
                var clip = original.Copy();
                clip.Id = NewId("clipe");
                clip.Media = mediaId;
                clip.Name = "Dublagem";
                clip.Duration = Math.Min(original.Duration, frames);
                original.Mute = true;
                var track = MusicRules.NewTrack(NewId("faixa"), $"dublada_{p.Tracks[at].Name}", at + 1);
                track.Clips.Add(clip);
                p.Tracks.Insert(at + 1, track);
            });
            if (media is not null) LoadMedia(media);
            Status(Linguagem.T("Dublagem pronta numa faixa nova. O clipe original ficou mudo como referência."), InfoBarSeverity.Success);
        }
        catch (Exception e) when (e is ConversionException or IOException) { Status(Linguagem.T(e.Message), InfoBarSeverity.Error); }
    }
}
