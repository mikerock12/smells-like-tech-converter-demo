using System.Text.Json;
using SmellsLikeTech.Converter.Core.Music;
using SmellsLikeTech.Converter.Engine.Music;

namespace SmellsLikeTech.Converter.Desktop.Pages;

/// <summary>
/// A onda de cada faixa como ela soa: depois do ganho dos clipes, do volume, do pan e dos efeitos
/// internos (VST3 fica de fora: o mixer gerenciado não carrega plug-ins). Mínimo e máximo por coluna
/// de <see cref="WaveColumn"/> quadros da linha do tempo, o canal mais alto conta.
/// </summary>
public sealed partial class MusicPage
{
    private const int WaveColumn = 1024;
    private readonly Dictionary<string, float[]> trackWaves = [];
    private readonly Dictionary<string, string> waveSignatures = [];
    private CancellationTokenSource? waveWork;
    private bool followPlayhead = true;

    /// <summary>O que muda a onda (nome, cor, solo, gravar e monitorar não mudam).</summary>
    private string WaveSignature(MusicProject p, MusicTrack t)
    {
        var bus = p.Buses.FirstOrDefault(b => b.Id == t.Output);
        var ready = t.Clips.Select(MusicTransform.SourceKey).Where(transformedSources.ContainsKey);
        var loaded = t.Clips.Select(c => peaks.ContainsKey(c.Media));
        return JsonSerializer.Serialize(new { t.GainDb, t.Pan, t.LeftTrimDb, t.RightTrimDb, t.Output, t.Effects, t.Sends, t.Automation, t.Clips, bus })
            + string.Join(',', ready) + string.Join(',', loaded) + p.SampleRate;
    }

    /// <summary>Recalcula sem pressa, uma faixa por vez, a onda das faixas que mudaram.</summary>
    private async void ScheduleWaves()
    {
        if (project is null) return;
        waveWork?.Cancel();
        var work = waveWork = new CancellationTokenSource();
        var token = work.Token;
        try
        {
            await Task.Delay(350, token);
            var p = project.Clone();
            foreach (var id in trackWaves.Keys.Where(id => p.Tracks.All(t => t.Id != id)).ToList())
            {
                trackWaves.Remove(id);
                waveSignatures.Remove(id);
            }

            var transformed = new Dictionary<string, IMusicSource>(transformedSources);
            var changed = false;
            foreach (var track in p.Tracks)
            {
                var signature = WaveSignature(p, track);
                if (waveSignatures.TryGetValue(track.Id, out var old) && old == signature) continue;
                float[]? wave = null;
                if (track.Clips.Count > 0)
                {
                    try { wave = await Task.Run(() => ComputeWave(p, track, transformed, token), token); }
                    catch (Exception e) when (e is IOException or InvalidOperationException or ArgumentException) { }
                }

                if (token.IsCancellationRequested || project?.Id != p.Id) return;
                if (wave is null) trackWaves.Remove(track.Id);
                else trackWaves[track.Id] = wave;
                waveSignatures[track.Id] = signature;
                changed = true;
            }

            if (changed) BuildLanes();
        }
        catch (OperationCanceledException) { }
    }

    private float[]? ComputeWave(MusicProject p, MusicTrack track, IReadOnlyDictionary<string, IMusicSource> transformed, CancellationToken token)
    {
        var end = track.Clips.Max(c => c.Start + c.Duration);
        var columns = (int)((end + WaveColumn - 1) / WaveColumn);
        if (columns <= 0 || columns > 4_000_000) return null;
        // Cópias próprias das mídias: o áudio que está tocando segue com as suas.
        var opened = new Dictionary<string, MappedWavSource>();
        try
        {
            foreach (var clip in track.Clips)
            {
                if (opened.ContainsKey(clip.Media)) continue;
                var path = Library.MediaPath(p.Id, clip.Media);
                if (File.Exists(path)) opened[clip.Media] = new MappedWavSource(path);
            }

            var mixer = new MusicMixer(p.SampleRate);
            foreach (var (id, source) in opened) mixer.SetSource(id, source);
            foreach (var (id, source) in transformed) mixer.SetSource(id, source);
            mixer.SetProject(p);
            var options = new MusicMixOptions { Only = track.Id, WithoutMaster = true };
            const int block = WaveColumn * 4;
            var left = new float[block];
            var right = new float[block];
            var wave = new float[columns * 2];
            for (var column = 0; column < columns; column += 4)
            {
                token.ThrowIfCancellationRequested();
                mixer.Process((long)column * WaveColumn, block, left, right, options);
                for (var k = 0; k < 4 && column + k < columns; k++)
                {
                    float min = 0, max = 0;
                    for (var i = k * WaveColumn; i < (k + 1) * WaveColumn; i++)
                    {
                        min = Math.Min(min, Math.Min(left[i], right[i]));
                        max = Math.Max(max, Math.Max(left[i], right[i]));
                    }

                    wave[(column + k) * 2] = min;
                    wave[(column + k) * 2 + 1] = max;
                }
            }

            return wave;
        }
        finally
        {
            foreach (var source in opened.Values) source.Dispose();
        }
    }

    /// <summary>
    /// Os pontos da onda de um clipe: a onda processada da faixa, se estiver pronta; senão, a da
    /// mídia com o volume da faixa e do clipe. Devolve se algum trecho passou de 0 dBFS.
    /// </summary>
    private bool ClipWavePoints(MusicTrack track, MusicClip clip, double width, double height, out List<Windows.Foundation.Point> highs, out List<Windows.Foundation.Point> lows)
    {
        highs = [];
        lows = [];
        var clipped = false;
        var steps = (int)Math.Min(4000, width);
        if (steps <= 0) return false;
        if (!clip.Mute && trackWaves.TryGetValue(track.Id, out var wave))
        {
            var columns = wave.Length / 2;
            for (var x = 0; x < steps; x++)
            {
                var from = clip.Start + x / (double)steps * clip.Duration;
                var to = clip.Start + (x + 1) / (double)steps * clip.Duration;
                float min = 0, max = 0;
                for (var k = (int)(from / WaveColumn); k <= Math.Min(columns - 1, (int)(to / WaveColumn)); k++)
                {
                    min = Math.Min(min, wave[k * 2]);
                    max = Math.Max(max, wave[k * 2 + 1]);
                }

                clipped |= max > 1 || min < -1;
                var px = x * width / steps;
                highs.Add(new(px, (1 - Math.Clamp(max, -1, 1)) / 2 * height));
                lows.Add(new(px, (1 - Math.Clamp(min, -1, 1)) / 2 * height));
            }

            return clipped;
        }

        if (!peaks.TryGetValue(clip.Media, out var p)) return false;
        var gain = (float)MusicRules.DbToLinear(track.GainDb + clip.GainDb);
        for (var x = 0; x < steps; x++)
        {
            var from = clip.SourceStart + x / (double)steps * clip.Duration * (clip.Speed ?? 1);
            var to = clip.SourceStart + (x + 1) / (double)steps * clip.Duration * (clip.Speed ?? 1);
            float min = 0, max = 0;
            for (var k = (int)(from / 256); k <= Math.Min(p.Length / 2 - 1, (int)(to / 256)); k++)
            {
                min = Math.Min(min, p[k * 2]);
                max = Math.Max(max, p[k * 2 + 1]);
            }

            var px = x * width / steps;
            highs.Add(new(px, (1 - Math.Clamp(max * gain, -1, 1)) / 2 * height));
            lows.Add(new(px, (1 - Math.Clamp(min * gain, -1, 1)) / 2 * height));
        }

        return false;
    }

    /// <summary>Tocando, a linha do tempo acompanha o cursor quando ele sai da parte visível.</summary>
    private void FollowPlayhead(long position)
    {
        if (!followPlayhead || engine is not { Playing: true } || lanesScroll is not { ViewportWidth: > 0 } scroll) return;
        var x = X(position);
        if (x >= scroll.HorizontalOffset && x <= scroll.HorizontalOffset + scroll.ViewportWidth * 0.9) return;
        scroll.ChangeView(Math.Clamp(x - scroll.ViewportWidth / 10, 0, scroll.ScrollableWidth), null, null, true);
    }
}
