using Microsoft.UI.Input;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using SmellsLikeTech.Converter.Core.Music;
using SmellsLikeTech.Converter.Engine.Music;
using Windows.System;
using Windows.UI;
using Windows.UI.Core;

namespace SmellsLikeTech.Converter.Desktop.Pages;

public sealed partial class MusicPage
{
    private sealed record ClipRegion(string Track, string Clip, long Start, long End);
    private readonly HashSet<string> selectedTracks = [];
    private readonly Dictionary<string, StackPanel> headerHighlights = [];
    private ClipRegion? region;
    private Rectangle? rangeOverlay;
    private MusicClip? clipboardClip;

    private static bool CtrlDown() =>
        InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Control).HasFlag(CoreVirtualKeyStates.Down);

    private static bool IsEditingControl(DependencyObject? source)
    {
        for (var item = source; item is not null && item is not Page; item = VisualTreeHelper.GetParent(item))
            if (item is TextBox or NumberBox or ComboBox or Slider or ButtonBase) return true;
        return false;
    }

    private Brush TrackBackground(string id) => (Brush)Application.Current.Resources[
        selectedTracks.Contains(id) || id == selectedTrack ? "BrandSurfaceAltBrush" : "BrandSurfaceBrush"];

    private void MarkTracks()
    {
        foreach (var (id, panel) in headerHighlights) panel.Background = TrackBackground(id);
    }

    private void SelectTrack(string id, bool extend = false, string? clip = null)
    {
        if (!extend) selectedTracks.Clear();
        else if (selectedTracks.Count == 0 && selectedTrack is { } previous) selectedTracks.Add(previous);
        if (extend && !selectedTracks.Add(id)) selectedTracks.Remove(id);
        else selectedTracks.Add(id);
        selectedTrack = selectedTracks.Contains(id) ? id : selectedTracks.FirstOrDefault();
        selectedClip = selectedTrack == id ? clip : null;
        region = null;
        MarkTracks();
    }

    private void UpdateRangeOverlay()
    {
        if (lanesCanvas is null || project is null) return;
        var track = region is null ? -1 : project.Tracks.Where(t => t.Hidden != true).ToList().FindIndex(t => t.Id == region.Track);
        if (region is not { } current || track < 0)
        {
            if (rangeOverlay is not null) rangeOverlay.Visibility = Visibility.Collapsed;
            return;
        }
        if (rangeOverlay is null)
        {
            rangeOverlay = new Rectangle
            {
                Fill = new SolidColorBrush(Color.FromArgb(88, 255, 190, 80)),
                Stroke = new SolidColorBrush(Color.FromArgb(255, 255, 190, 80)),
                StrokeThickness = 1, IsHitTestVisible = false, Height = RowHeight - 12,
            };
            lanesCanvas.Children.Add(rangeOverlay);
        }
        rangeOverlay.Visibility = Visibility.Visible;
        rangeOverlay.Width = Math.Max(1, X(current.End - current.Start));
        Canvas.SetLeft(rangeOverlay, X(current.Start));
        Canvas.SetTop(rangeOverlay, RulerHeight + 6 + track * RowHeight);
    }

    private void BindClipPointer(Border border, MusicTrack track, MusicClip clip, double top)
    {
        uint? pointer = null;
        double origin = 0;
        long anchor = 0;
        var moving = false;
        var dragged = false;
        border.PointerPressed += (_, e) =>
        {
            var point = e.GetCurrentPoint(lanesCanvas);
            if (!point.Properties.IsLeftButtonPressed || pointer is not null || engine?.IsRecording == true) return;
            moving = CtrlDown();
            origin = point.Position.X;
            anchor = Math.Clamp(MusicRules.Round(origin / zoom * Rate), clip.Start, clip.End);
            dragged = false;
            if (!border.CapturePointer(e.Pointer)) return;
            pointer = e.Pointer.PointerId;
            lanesScroll?.Focus(FocusState.Pointer);
            e.Handled = true;
        };
        border.PointerMoved += (_, e) =>
        {
            if (pointer != e.Pointer.PointerId) return;
            var x = e.GetCurrentPoint(lanesCanvas).Position.X;
            dragged |= Math.Abs(x - origin) >= 4;
            if (!dragged) return;
            if (moving) Canvas.SetLeft(border, X(Snap(clip.Start + (x - origin) / zoom * Rate)));
            else
            {
                var end = Math.Clamp(MusicRules.Round(x / zoom * Rate), clip.Start, clip.End);
                region = new ClipRegion(track.Id, clip.Id, Math.Min(anchor, end), Math.Max(anchor, end));
                UpdateRangeOverlay();
            }
        };
        border.PointerReleased += (_, e) =>
        {
            if (pointer != e.Pointer.PointerId) return;
            pointer = null;
            border.ReleasePointerCapture(e.Pointer);
            e.Handled = true;
            if (moving && dragged)
            {
                var frame = Snap(clip.Start + (e.GetCurrentPoint(lanesCanvas).Position.X - origin) / zoom * Rate);
                SelectTrack(track.Id, clip: clip.Id);
                if (frame != clip.Start)
                {
                    Edit(p => Track(p, track.Id).Clips.First(c => c.Id == clip.Id).Start = frame);
                    return;
                }
            }
            else
            {
                var selected = region;
                SelectTrack(track.Id, moving, clip.Id);
                if (dragged && selected is { } range && range.End > range.Start) region = range;
            }
            BuildLanes();
            BuildClipPanel();
        };
        border.PointerCaptureLost += (_, e) =>
        {
            if (pointer != e.Pointer.PointerId) return;
            pointer = null;
            Canvas.SetLeft(border, X(clip.Start));
            Canvas.SetTop(border, top + 6);
            region = null;
            UpdateRangeOverlay();
        };
    }

    private enum RegionEdit { Split, Keep, Remove, Gain }

    private void EditRange(ClipRegion range, RegionEdit action, double adjustment = 0, MusicMedia? rendered = null)
    {
        var clip = project?.Tracks.FirstOrDefault(t => t.Id == range.Track)?.Clips.Find(c => c.Id == range.Clip);
        if (clip is null || range.Start < clip.Start || range.End > clip.End || range.End <= range.Start) return;
        var slices = new List<MusicClip>(3);
        if (action != RegionEdit.Keep && range.Start > clip.Start) slices.Add(clip.Slice(clip.Start, range.Start, NewId("clipe")));
        var middle = clip.Slice(range.Start, range.End, clip.Id);
        if (action != RegionEdit.Remove)
        {
            middle.GainDb = Math.Clamp(middle.GainDb + adjustment, -60, 24);
            if (rendered is not null)
            {
                middle.Media = rendered.Id;
                middle.SourceStart = 0;
            }
            slices.Add(middle);
        }
        if (action != RegionEdit.Keep && range.End < clip.End) slices.Add(clip.Slice(range.End, clip.End, NewId("clipe")));
        selectedClip = action == RegionEdit.Remove ? null : clip.Id;
        if (action is RegionEdit.Remove or RegionEdit.Keep or RegionEdit.Split) region = null;
        Edit(p =>
        {
            if (rendered is not null) p.Media.Add(rendered);
            var clips = Track(p, range.Track).Clips;
            var at = clips.IndexOf(clip);
            clips.RemoveAt(at);
            clips.InsertRange(at, slices);
        });
    }

    private void AddRangeControls(MusicTrack track, MusicClip clip, ClipRegion range)
    {
        var title = $"Trecho {range.Start / (double)Rate:0.000}–{range.End / (double)Rate:0.000} s";
        ClipPanel.Children.Add(new TextBlock { Text = title, VerticalAlignment = VerticalAlignment.Center });
        void ButtonFor(string label, Action action)
        {
            var button = new Button { Content = label };
            button.Click += (_, _) => action();
            ClipPanel.Children.Add(button);
        }
        ButtonFor("Dividir nas bordas", () => EditRange(range, RegionEdit.Split));
        ButtonFor("Manter só o trecho", () => EditRange(range, RegionEdit.Keep));
        ButtonFor("Excluir trecho", () => EditRange(range, RegionEdit.Remove));
        var gain = new NumberBox { Header = Linguagem.T("Trecho (dB)"), Minimum = -60, Maximum = 24, Value = -3, SmallChange = 0.5,
            SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact };
        ClipPanel.Children.Add(gain);
        ButtonFor("Aplicar ganho", () => { if (double.IsFinite(gain.Value)) EditRange(range, RegionEdit.Gain, gain.Value); });
        var effects = new ComboBox { Header = Linguagem.T("Efeito no trecho"), ItemsSource = MusicDsp.Catalog.Select(d => d.Label).ToList(), SelectedIndex = 0 };
        ClipPanel.Children.Add(effects);
        ButtonFor("Aplicar efeito", () => _ = RenderRangeEffectAsync(range, track, clip, MusicDsp.Catalog[effects.SelectedIndex].Kind));
    }

    private async Task RenderRangeEffectAsync(ClipRegion range, MusicTrack track, MusicClip clip, string kind)
    {
        if (project is not { } owner || work is not null) return;
        var id = NewId("efeito");
        var output = Library.MediaPath(owner.Id, id);
        var input = Library.MediaPath(owner.Id, clip.Media);
        var part = clip.Slice(range.Start, range.End, clip.Id);
        var length = Math.Max(1, MusicRules.Round(part.Duration * (part.Speed ?? 1)));
        var effect = MusicDsp.NewEffect(kind, NewId("fx"));
        using var cancel = new CancellationTokenSource();
        work = cancel;
        var saved = false;
        try
        {
            Status("Aplicando efeito ao trecho…", InfoBarSeverity.Informational);
            await Task.Run(() =>
            {
                using var source = new MappedWavSource(input);
                using var writer = new StreamingWavWriter(output, 2, Rate);
                var chain = new MusicChain(Rate);
                chain.Sync([effect]);
                const int block = 8192;
                float[][] channels = [new float[block], new float[block]];
                for (long n = 0; n < length; n += block)
                {
                    cancel.Token.ThrowIfCancellationRequested();
                    var count = (int)Math.Min(block, length - n);
                    for (var c = 0; c < 2; c++) source.Copy(c, part.SourceStart + n, count, channels[c]);
                    chain.Process(channels[0], channels[1], count);
                    writer.Write(channels, 0, count);
                }
            }, cancel.Token);
            if (project != owner || !track.Clips.Contains(clip)) return;
            var media = new MusicMedia { Id = id, Name = "Trecho com efeito.wav", SampleRate = Rate, Channels = 2, Frames = length, Origin = clip.Media };
            EditRange(range, RegionEdit.Gain, rendered: media);
            saved = owner.Media.Contains(media);
            if (saved)
            {
                LoadMedia(media);
                BuildLanes();
                Status("Efeito aplicado ao trecho selecionado.", InfoBarSeverity.Success);
            }
        }
        catch (Exception error) when (error is IOException or Core.ConversionException or OperationCanceledException)
        {
            Status(error.Message, InfoBarSeverity.Error);
        }
        finally
        {
            if (!saved && File.Exists(output)) File.Delete(output);
            work = null;
        }
    }

    private bool HandleTimelineKey(VirtualKey key, bool ctrl)
    {
        if (project is null || engine?.IsRecording == true) return false;
        if (InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Menu).HasFlag(CoreVirtualKeyStates.Down)) return false;
        var targets = project.Tracks.Where(t => t.Hidden != true && (selectedTracks.Count == 0 ? t.Id == selectedTrack : selectedTracks.Contains(t.Id))).ToArray();
        switch (key)
        {
            case VirtualKey.A when ctrl:
                selectedTracks.UnionWith(project.Tracks.Where(t => t.Hidden != true).Select(t => t.Id));
                selectedTrack = selectedTracks.FirstOrDefault();
                selectedClip = null;
                region = null;
                MarkTracks();
                BuildLanes();
                BuildClipPanel();
                return true;
            case VirtualKey.S when ctrl:
                SaveNow();
                return true;
            case VirtualKey.M when !ctrl && targets.Length > 0:
                var mute = targets.Any(t => !t.Mute);
                Edit(_ => { foreach (var track in targets) track.Mute = mute; });
                return true;
            case VirtualKey.S when !ctrl && targets.Length > 0:
                var solo = targets.Any(t => !t.Solo);
                Edit(_ => { foreach (var track in targets) track.Solo = solo; });
                return true;
            case VirtualKey.Escape when region is not null || selectedClip is not null || selectedTracks.Count > 0:
                region = null;
                selectedTracks.Clear();
                selectedTrack = selectedClip = null;
                MarkTracks();
                BuildLanes();
                BuildClipPanel();
                return true;
            case VirtualKey.Delete when !ctrl && region is { } remove:
                EditRange(remove, RegionEdit.Remove);
                return true;
            case VirtualKey.C or VirtualKey.X when ctrl:
                var track = project.Tracks.FirstOrDefault(t => t.Clips.Any(c => c.Id == selectedClip));
                var clip = track?.Clips.First(c => c.Id == selectedClip);
                if (track is null || clip is null) return false;
                var copy = region is { } r && r.Clip == clip.Id ? r : new ClipRegion(track.Id, clip.Id, clip.Start, clip.End);
                clipboardClip = clip.Slice(copy.Start, copy.End, clip.Id);
                if (key == VirtualKey.X) EditRange(copy, RegionEdit.Remove);
                return true;
            case VirtualKey.V when ctrl && clipboardClip is { } copied && selectedTrack is { } destination:
                if (!project.Media.Any(m => m.Id == copied.Media)) return false;
                var paste = copied.Copy();
                paste.Id = NewId("clipe");
                paste.Start = engine?.Position ?? 0;
                selectedClip = paste.Id;
                region = null;
                Edit(p => Track(p, destination).Clips.Add(paste));
                return true;
            default:
                return false;
        }
    }
}
