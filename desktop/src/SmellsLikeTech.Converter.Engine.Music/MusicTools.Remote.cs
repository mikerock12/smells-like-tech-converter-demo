using System.Globalization;
using System.Text.Json.Nodes;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Music;
using SmellsLikeTech.Converter.Core.Remote;

namespace SmellsLikeTech.Converter.Engine.Music;

/// <summary>
/// As etapas pesadas na VPS ou no Colab do cliente. Só a rede neural sai deste computador: a
/// leitura, o refino dos agudos, o resíduo, a restauração do núcleo e a gravação continuam aqui.
/// </summary>
public sealed partial class MusicTools
{
    /// <summary>O cliente ligou o motor remoto: RoFormer, Rock Precision, Dry Paint e Apollo vão para ele.</summary>
    public bool UsesRemote => remote?.Enabled == true;
    public bool RockUsable => SupportsRockPrecision && (UsesRemote || RockReady);
    public bool DuetUsable => UsesRemote || HasRockDuet;
    public bool GuitarUsable => UsesRemote || HasDryPaintGuitar;

    private static RemoteModel ModelOf(RoFormerManifest m) => new(m.FileName, m.Bytes, m.Sha256);

    private static RemoteStage Specialist(string kind, MusicRockDuet.Model m, JsonObject settings)
    {
        settings["quadros"] = m.Frames;
        settings["contexto"] = m.Context;
        settings["transicao"] = m.Transition;
        return new RemoteStage(kind, new RemoteModel(m.File, m.Bytes, m.Hash), settings, kind == "dueto" ? 0.6 : 0.4);
    }

    private static RemoteStage DuetStage() => Specialist("dueto", MusicRockDuet.Duet, new JsonObject
    {
        ["guia"] = "voz_principal", ["fundo"] = "backing_vocal", ["principal"] = "voz_principal", ["outra"] = "backing_vocal",
    });

    private static RemoteStage GuitarStage() => Specialist("guitarra", MusicRockDuet.Guitar, new JsonObject
    {
        ["entrada"] = "guitarra", ["principal"] = "guitarra_solo", ["outra"] = "guitarra_base",
    });

    private async Task<IReadOnlyList<(MusicStemDefinition Stem, string Path)>> SeparateRemotelyAsync(string input, string outputFolder, int rate,
        IProgress<(string Stage, double Fraction)>? progress, CancellationToken token, bool refineHighs, RoFormerManifest manifest, bool splitVoice,
        int strength, IDictionary<string, string>? presence, bool splitGuitar, bool duet)
    {
        var stems = manifest.Stems(splitVoice);
        var work = Path.Combine(tempRoot, $"separacao-{Guid.NewGuid():N}");
        Directory.CreateDirectory(work);
        var results = new List<(MusicStemDefinition Stem, string Path)>();
        string At44(string id) => Path.Combine(work, $"{id}-44k.wav");
        try
        {
            progress?.Report(("Preparando o áudio", 0));
            await FfmpegAsync(["-hide_banner", "-nostdin", "-y", "-i", input, "-vn", "-ac", "2", "-ar", "44100", "-c:a", "pcm_f32le", At44("entrada")], token);
            var leaves = stems.Take(stems.Count - 1).Select(s => s.Id).ToList();
            var separate = new RemoteStage(manifest.IsRock ? "rock" : "roformer", ModelOf(manifest), new JsonObject
            {
                ["entrada"] = "entrada", ["forca"] = strength,
                ["cabecas"] = new JsonArray([.. leaves.Select(id => (JsonNode)new JsonObject { ["id"] = id, ["indice"] = Array.IndexOf(manifest.HeadIds, id) })]),
            });
            var specialists = new List<RemoteStage>();
            if (duet) specialists.Add(DuetStage());
            if (splitGuitar) specialists.Add(GuitarStage());
            List<string> Final(IEnumerable<string> ids) => [.. ids.SelectMany(id => splitGuitar && id == "guitarra" ? ["guitarra_base", "guitarra_solo"] : new[] { id })];

            if (!refineHighs || specialists.Count == 0)
            {
                var delivered = Final(leaves);
                await RemoteStagesAsync(["entrada"], [separate, .. specialists], delivered, At44, work, progress, token);
                await ResidualAsync(At44("entrada"), [.. delivered.Select(At44)], At44("outros"), token);
                if (refineHighs) await RefineAsync();
            }
            else
            {
                // O refino usa todas as faixas e roda aqui, antes de dividir vozes e guitarras: duas idas.
                await RemoteStagesAsync(["entrada"], [separate], leaves, At44, work, progress is null ? null : new VoiceProgress(progress, 0, 0.6), token);
                await ResidualAsync(At44("entrada"), [.. leaves.Select(At44)], At44("outros"), token);
                await RefineAsync();
                List<string> parents = [];
                if (duet) parents.AddRange(["voz_principal", "backing_vocal"]);
                if (splitGuitar) parents.Add("guitarra");
                await RemoteStagesAsync(parents, specialists, Final(parents), At44, work, progress is null ? null : new VoiceProgress(progress, 0.6, 1), token);
            }
            if (presence is not null)
                await Task.Run(() =>
                {
                    using var reference = new MappedWavSource(At44("entrada"));
                    foreach (var stem in stems.Where(s => s.Id is "piano" or "backing_vocal"))
                    {
                        using var leaf = new MappedWavSource(At44(stem.Id));
                        presence[stem.Id] = ClassifyRockPresence(reference, leaf, token);
                    }
                }, token);

            Directory.CreateDirectory(outputFolder);
            foreach (var stem in RockGuitarStems(stems, splitGuitar))
            {
                progress?.Report(($"Voltando {stem.Label} à taxa do projeto", 1));
                var output = Path.Combine(outputFolder, $"{stem.Id}-{Guid.NewGuid():N}.wav");
                results.Add((stem, output));
                await ResampleAsync(At44(stem.Id), output, rate, token);
            }
            return results;

            Task RefineAsync()
            {
                progress?.Report(("Refinando os agudos", 0));
                return Task.Run(() => RefineHighs([.. stems.Select(s => At44(s.Id))], MusicSeparation.ModelRate, token), token);
            }
        }
        catch
        {
            foreach (var (_, path) in results) File.Delete(path);
            throw;
        }
        finally
        {
            try { Directory.Delete(work, true); } catch (IOException) { }
        }
    }

    private async Task RestoreRemotelyAsync(string input, string output, double cutoffHz, double mix, string work,
        IProgress<(string Stage, double Fraction)>? progress, CancellationToken token)
    {
        var stage = new RemoteStage("apollo", new RemoteModel(MusicApollo.FileName, MusicApollo.Bytes, MusicApollo.Sha256),
            new JsonObject { ["entrada"] = "entrada", ["saida"] = "restaurado", ["corteHz"] = cutoffHz, ["mistura"] = Math.Clamp(mix, 0, 1) });
        await RemoteStagesAsync(["entrada"], [stage], ["restaurado"], id => id == "entrada" ? input : output, work, progress, token);
    }

    /// <summary>Manda as faixas em FLAC de 24 bits, roda as etapas e grava as devolvidas em WAV float.</summary>
    private async Task RemoteStagesAsync(IReadOnlyList<string> inputs, IReadOnlyList<RemoteStage> stages, IReadOnlyList<string> deliver, Func<string, string> pathOf,
        string work, IProgress<(string Stage, double Fraction)>? progress, CancellationToken token)
    {
        progress?.Report(("Comprimindo o áudio sem perdas para o envio", 0));
        long frames = 0;
        var tracks = new List<RemoteTrack>();
        foreach (var id in inputs)
        {
            double peak = 0;
            await Task.Run(() =>
            {
                using var source = new MappedWavSource(pathOf(id));
                frames = source.Frames;
                var block = new float[Block];
                for (long i = 0; i < frames; i += Block)
                {
                    token.ThrowIfCancellationRequested();
                    var n = (int)Math.Min(Block, frames - i);
                    for (var c = 0; c < 2; c++)
                    {
                        source.Copy(c, i, n, block);
                        for (var k = 0; k < n; k++) peak = Math.Max(peak, Math.Abs(block[k]));
                    }
                }
            }, token);
            if (frames <= 0 || !double.IsFinite(peak)) throw new ConversionException("invalid_wav", "O áudio está vazio ou tem amostras inválidas.");
            // Acima de 0 dBFS o FLAC cortaria: vai reduzido, com o ganho anotado.
            var gain = peak < 0.999 ? 1 : 0.999 / peak;
            var flac = Path.Combine(work, $"{id}-envio.flac");
            await FfmpegAsync(["-hide_banner", "-nostdin", "-y", "-i", pathOf(id), "-af", Volume(gain), "-c:a", "flac", "-sample_fmt", "s32", "-bits_per_raw_sample", "24", flac], token);
            tracks.Add(new RemoteTrack(id, flac, gain));
        }
        var results = await remote!.RunAsync(tracks, stages, deliver, work, progress, token);
        foreach (var id in deliver)
        {
            var track = results.Single(r => r.Name == id);
            await FfmpegAsync(["-hide_banner", "-nostdin", "-y", "-i", track.Path, "-af", Volume(1 / track.Gain), "-c:a", "pcm_f32le", pathOf(id)], token);
            using var source = new MappedWavSource(pathOf(id));
            if (source.Frames != frames || source.Channels != 2) throw new ConversionException("remote_protocol", "Uma faixa voltou da máquina remota com outra duração.");
        }
    }

    private static string Volume(double gain) => $"volume={gain.ToString("R", CultureInfo.InvariantCulture)}:precision=double";

    /// <summary>"Outros" é o que sobra da música: calculado aqui, a soma das faixas continua a original.</summary>
    private static Task ResidualAsync(string mixture, IReadOnlyList<string> leaves, string output, CancellationToken token) => Task.Run(() =>
    {
        using var source = new MappedWavSource(mixture);
        var parts = leaves.Select(l => new MappedWavSource(l)).ToList();
        try
        {
            using var writer = new StreamingWavWriter(output, 2, MusicSeparation.ModelRate);
            float[][] rest = [new float[Block], new float[Block]];
            var part = new float[Block];
            for (long i = 0; i < source.Frames; i += Block)
            {
                token.ThrowIfCancellationRequested();
                var n = (int)Math.Min(Block, source.Frames - i);
                for (var c = 0; c < 2; c++)
                {
                    source.Copy(c, i, n, rest[c]);
                    foreach (var leaf in parts)
                    {
                        leaf.Copy(c, i, n, part);
                        for (var k = 0; k < n; k++) rest[c][k] -= part[k];
                    }
                }
                writer.Write(rest, 0, n);
            }
        }
        finally { foreach (var leaf in parts) leaf.Dispose(); }
    }, token);
}
