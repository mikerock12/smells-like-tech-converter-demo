using System.Net.Http;
using System.Security.Cryptography;
using Microsoft.ML.OnnxRuntime;
using Microsoft.ML.OnnxRuntime.Tensors;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Music;
using SmellsLikeTech.Converter.Core.Remote;
using SmellsLikeTech.Converter.Infrastructure.Execution;

namespace SmellsLikeTech.Converter.Engine.Music;

public sealed record MusicProjectSummary(string Id, string Title, int Tracks, DateTime Updated);

public sealed record MusicExportRequest(string Format, string Master, bool OnlyLoop, bool EachTrack, bool Tail, string? Track = null);

public sealed record MusicExported(string Path, MusicMeasures? Measures, double? GainDb);

/// <summary>
/// Onde a criacao musical do Windows guarda os projetos: &lt;dados&gt;/musica/&lt;id&gt;/projeto.json e
/// midias/&lt;id&gt;.wav (float32 na taxa do projeto). O projeto e gravado num temporario e trocado
/// de uma vez; a midia importada nunca e alterada.
/// </summary>
public sealed class MusicLibrary(string root)
{
    public string Root { get; } = Path.Combine(root, "musica");

    public string Folder(string projectId) => Path.Combine(Root, projectId);

    public string MediaPath(string projectId, string mediaId) => Path.Combine(Folder(projectId), "midias", $"{mediaId}.wav");

    public IReadOnlyList<MusicProjectSummary> List()
    {
        if (!Directory.Exists(Root)) return [];
        var list = new List<MusicProjectSummary>();
        foreach (var folder in Directory.EnumerateDirectories(Root))
        {
            try
            {
                var project = Load(Path.GetFileName(folder));
                list.Add(new MusicProjectSummary(project.Id, project.Title, project.Tracks.Count, File.GetLastWriteTime(Path.Combine(folder, "projeto.json"))));
            }
            catch (Exception e) when (e is IOException or ConversionException or System.Text.Json.JsonException)
            {
            }
        }

        return [.. list.OrderByDescending(p => p.Updated)];
    }

    public MusicProject Load(string id)
    {
        var folder = Folder(id);
        var path = Path.Combine(folder, "projeto.json");
        if (!File.Exists(path) && File.Exists(path + ".tmp")) path += ".tmp";
        return MusicProject.Parse(File.ReadAllText(path));
    }

    public void Save(MusicProject project)
    {
        var folder = Folder(project.Id);
        Directory.CreateDirectory(Path.Combine(folder, "midias"));
        var path = Path.Combine(folder, "projeto.json");
        File.WriteAllText(path + ".tmp", project.ToJson());
        File.Move(path + ".tmp", path, overwrite: true);
    }

    public void Delete(string id) => Directory.Delete(Folder(id), recursive: true);

    /// <summary>WAVs no disco que o projeto nao conhece: tomadas de uma gravacao interrompida.</summary>
    public IReadOnlyList<(string Id, long Frames, int Channels)> LooseMedia(MusicProject project)
    {
        var folder = Path.Combine(Folder(project.Id), "midias");
        if (!Directory.Exists(folder)) return [];
        var known = project.Media.Select(m => m.Id).ToHashSet();
        var loose = new List<(string, long, int)>();
        foreach (var file in Directory.EnumerateFiles(folder, "*.wav"))
        {
            var id = Path.GetFileNameWithoutExtension(file);
            if (known.Contains(id) || new FileInfo(file).Length <= 44) continue;
            try
            {
                using var source = new MappedWavSource(file);
                loose.Add((id, source.Frames, source.Channels));
            }
            catch (Exception e) when (e is IOException or ConversionException)
            {
            }
        }

        return loose;
    }
}

/// <summary>Importacao, exportacao, separacao e limpeza da criacao musical (FFmpeg + nucleo comum).</summary>
public sealed partial class MusicTools(Func<string> ffmpegPath, ProcessRunner runner, string tempRoot, string modelsRoot, bool useLegacyRockPath = false, MusicVstLibrary? vstLibrary = null, IRemoteMotor? remote = null)
{
    private async Task FfmpegAsync(IReadOnlyList<string> arguments, CancellationToken token)
    {
        Directory.CreateDirectory(tempRoot);
        var result = await runner.RunAsync(new CommandSpec(ffmpegPath(), arguments), tempRoot, tempRoot, cancellationToken: token);
        if (result.ExitCode != 0)
        {
            var tail = result.StandardError.Length > 400 ? result.StandardError[^400..] : result.StandardError;
            throw new ConversionException("ffmpeg_failed", $"O FFmpeg não conseguiu processar o áudio. {tail.Trim()}");
        }
    }

    /// <summary>
    /// Decodifica qualquer audio para WAV float32 na taxa do projeto (mono continua mono; mais de 2 canais vira estereo).
    /// Com <paramref name="inTime"/>, o som começa no zero do vídeo, mesmo quando a trilha começa depois ou tem falhas.
    /// </summary>
    public async Task<(long Frames, int Channels)> ImportAsync(string input, string output, int rate, CancellationToken token, bool inTime = false)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(output)!);
        await FfmpegAsync(["-hide_banner", "-nostdin", "-y", "-i", input, "-vn", "-af", (inTime ? "aresample=async=1:first_pts=0," : "") + "aformat=channel_layouts=mono|stereo", "-ar", rate.ToString(System.Globalization.CultureInfo.InvariantCulture), "-c:a", "pcm_f32le", output], token);
        using var source = new MappedWavSource(output);
        if (source.Frames > (long)rate * 7200) throw new ConversionException("too_long", "O áudio passa de 2 horas.");
        return (source.Frames, source.Channels);
    }

    /// <summary>
    /// Troca o áudio de um vídeo pelo WAV dado, copiando a imagem sem recodificar. A trilha nova
    /// sai em AAC (MP4, MOV, MKV) ou Opus (WebM); legendas e capítulos do original continuam.
    /// </summary>
    public Task ReplaceAudioAsync(string video, string audio, string output, CancellationToken token)
    {
        var webm = output.EndsWith(".webm", StringComparison.OrdinalIgnoreCase);
        string[] codec = webm ? ["-c:a", "libopus", "-b:a", "192k"] : ["-c:a", "aac", "-b:a", "192k"];
        string[] extra = output.EndsWith(".mp4", StringComparison.OrdinalIgnoreCase) || output.EndsWith(".mov", StringComparison.OrdinalIgnoreCase)
            ? ["-movflags", "+faststart"] : [];
        return FfmpegAsync(["-hide_banner", "-nostdin", "-y", "-i", video, "-i", audio, "-map", "0:v", "-map", "1:a:0", "-map", "0:s?",
            "-c:v", "copy", "-c:s", "copy", .. codec, "-map_metadata", "0", .. extra, output], token);
    }

    /// <summary>Reamostra um WAV float com o FFmpeg (soxr quando houver, senão o padrão).</summary>
    public Task ResampleAsync(string input, string output, int rate, CancellationToken token) =>
        FfmpegAsync(["-hide_banner", "-nostdin", "-y", "-i", input, "-ar", rate.ToString(System.Globalization.CultureInfo.InvariantCulture), "-c:a", "pcm_f32le", output], token);

    /// <summary>A mistura (com master) ou cada faixa, no formato pedido.</summary>
    public async Task<IReadOnlyList<MusicExported>> ExportAsync(MusicProject project, Func<MusicMedia, string> mediaPath, MusicExportRequest request, string folder, IProgress<(string Stage, double Fraction)>? progress, CancellationToken token)
    {
        var format = MusicMastering.Formats.FirstOrDefault(f => f.Id == request.Format) ?? throw new ConversionException("invalid_format", "Formato desconhecido.");
        var useLoop = request.OnlyLoop && project.Loop.End > project.Loop.Start;
        var start = useLoop ? project.Loop.Start : 0;
        var end = useLoop ? project.Loop.End : MusicRules.DurationInFrames(project);
        if (end <= start) throw new ConversionException("empty_project", "Não há nada para exportar: grave ou importe uma faixa primeiro.");
        var frames = (int)(end - start + (request.Tail ? MusicMixer.TailInFrames(project) : 0));
        var title = SafeName(project.Title);
        var targets = request.Track is { } only
            ? project.Tracks.Where(t => t.Id == only).Select(t => (Id: (string?)t.Id, Name: $"{title}-{SafeName(t.Name)}")).ToList()
            : request.EachTrack
                ? project.Tracks.Where(t => t.Clips.Any(c => !c.Mute)).Select(t => (Id: (string?)t.Id, Name: $"{title}-{SafeName(t.Name)}")).ToList()
                : [(Id: (string?)null, Name: title)];
        var results = new List<MusicExported>();
        Directory.CreateDirectory(folder);
        for (var i = 0; i < targets.Count; i++)
        {
            token.ThrowIfCancellationRequested();
            var (id, name) = targets[i];
            progress?.Report((id is null ? "Mixando" : $"Mixando {name}", i / (double)targets.Count));
            var sources = new Dictionary<string, IMusicSource>();
            try
            {
                foreach (var media in project.Media) sources[media.Id] = new MappedWavSource(mediaPath(media));
                foreach (var clip in project.Tracks.SelectMany(t => t.Clips).Where(MusicTransform.IsTransformed).GroupBy(MusicTransform.SourceKey).Select(g => g.First()))
                {
                    token.ThrowIfCancellationRequested();
                    if (!sources.TryGetValue(clip.Media, out var original)) continue;
                    var transformed = MusicTransform.Transform(MusicTransform.ReadAll(original), project.SampleRate, clip.Speed ?? 1, clip.Semitones ?? 0, clip.PreservePitch ?? true);
                    sources[MusicTransform.SourceKey(clip)] = new MemoryMusicSource(transformed);
                }
                var (left, right) = await Task.Run(() => RenderExport(project, sources, start, frames, id, token), token);
                MusicMeasures? measures = null;
                double? gain = null;
                if (id is null)
                {
                    progress?.Report(("Masterizando", (i + 0.8) / targets.Count));
                    if (project.Master.Speed is not (null or 1) || project.Master.Semitones is not (null or 0))
                    {
                        var channels = await Task.Run(() => MusicTransform.Transform([left, right], project.SampleRate,
                            project.Master.Speed ?? 1, project.Master.Semitones ?? 0, project.Master.PreservePitch ?? true), token);
                        (left, right) = (channels[0], channels[1]);
                    }
                    var mastered = await Task.Run(() => MusicMastering.Master(left, right, project.SampleRate, request.Master), token);
                    (left, right, measures, gain) = (mastered.Left, mastered.Right, mastered.After, mastered.GainDb);
                }

                progress?.Report(("Codificando", (i + 0.9) / targets.Count));
                var path = Path.Combine(folder, $"{name}.{format.Extension}");
                if (format.Extension == "wav")
                {
                    await using var stream = File.Create(path);
                    MusicMastering.WriteWav(stream, [left, right], project.SampleRate, format.Bits);
                }
                else
                {
                    var temp = Path.Combine(tempRoot, $"export-{Guid.NewGuid():N}.wav");
                    Directory.CreateDirectory(tempRoot);
                    await using (var stream = File.Create(temp)) MusicMastering.WriteWav(stream, [left, right], project.SampleRate, 32);
                    try
                    {
                        string[] codec = format.Id switch
                        {
                            "flac" => ["-c:a", "flac", "-sample_fmt", "s32", "-bits_per_raw_sample", "24"],
                            "mp3" => ["-c:a", "libmp3lame", "-b:a", "320k"],
                            "aac" => ["-c:a", "aac", "-b:a", "256k"],
                            "opus" => ["-c:a", "libopus", "-b:a", "192k"],
                            _ => throw new ConversionException("invalid_format", "Formato desconhecido.")
                        };
                        await FfmpegAsync(["-hide_banner", "-nostdin", "-y", "-i", temp, .. codec, path], token);
                    }
                    finally
                    {
                        File.Delete(temp);
                    }
                }

                results.Add(new MusicExported(path, measures, gain));
            }
            finally
            {
                foreach (var source in sources.Values) (source as IDisposable)?.Dispose();
            }
        }

        progress?.Report(("Pronto", 1));
        return results;
    }

    private (float[] Left, float[] Right) RenderExport(MusicProject project,
        Dictionary<string, IMusicSource> sources, long start, int frames, string? trackId, CancellationToken token)
    {
        var efeitos = project.Tracks.SelectMany(faixa => faixa.Effects)
            .Concat(project.Buses.SelectMany(barramento => barramento.Effects)).Concat(project.Master.Effects)
            .Where(efeito => efeito.Kind == "vst3" && efeito.Enabled != false).ToArray();
        if (efeitos.Length == 0)
            return MusicMixer.Render(project, sources, start, frames, trackId, metronome: project.Metronome.InExport);

        if (!MusicNative.HasVst3)
            throw new ConversionException("vst3_unavailable", "A exportação deste projeto precisa do host VST3 do Windows.");

        var instalados = vstLibrary is not null ? vstLibrary.Scan() : MusicNative.ScanPlugins();
        foreach (var efeito in efeitos)
        {
            if (efeito.Extra is not null && efeito.Extra.TryGetValue("caminho", out var caminho) &&
                efeito.Extra.TryGetValue("classe", out var classe) && caminho.ValueKind == System.Text.Json.JsonValueKind.String &&
                classe.ValueKind == System.Text.Json.JsonValueKind.String && instalados.Any(plugin =>
                    string.Equals(plugin.Path, caminho.GetString(), StringComparison.OrdinalIgnoreCase) &&
                    string.Equals(plugin.ClassId, classe.GetString(), StringComparison.OrdinalIgnoreCase))) continue;
            throw new ConversionException("vst3_missing", "Um VST3 ativo do projeto não foi encontrado. Instale o efeito ou desligue-o antes de exportar.");
        }

        using var mixer = new MusicNative.Mixer(project.SampleRate);
        foreach (var (chave, fonte) in sources)
        {
            token.ThrowIfCancellationRequested();
            if (fonte.Frames == 0) continue;
            var canais = MusicTransform.ReadAll(fonte);
            if (canais.Length == 1) mixer.SetSource(chave, canais[0]);
            else mixer.SetSource(chave, canais[0], canais[1]);
        }
        mixer.SetProject(project);
        var left = new float[frames];
        var right = new float[frames];
        const int bloco = 4096;
        for (var offset = 0; offset < frames; offset += bloco)
        {
            token.ThrowIfCancellationRequested();
            var n = Math.Min(bloco, frames - offset);
            mixer.Render(start + offset, left.AsSpan(offset, n), right.AsSpan(offset, n), trackId,
                metronome: project.Metronome.InExport);
        }
        return (left, right);
    }

    private static string SafeName(string text)
    {
        var clean = new string([.. text.Normalize(System.Text.NormalizationForm.FormD).Where(c => char.IsAsciiLetterOrDigit(c) || c is ' ' or '-' or '_')]).Trim().Replace(' ', '-');
        return clean.Length == 0 ? "musica" : clean.Length > 60 ? clean[..60] : clean;
    }

    public string ModelPath => Path.Combine(modelsRoot, "musica", MusicSeparation.ModelFile);
    private string RoFormerPath => Path.Combine(modelsRoot, "musica", MusicRoFormer.FileName);
    private static readonly SemaphoreSlim ModelDownloads = new(1, 1);

    private static string? ExperimentalModelPath => Environment.GetEnvironmentVariable("SLT_MUSIC_ROFORMER_ONNX");
    private static string OldRockInstallPath => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "SmellsLikeTechConverter", "Modelos", "musica", RoFormerManifest.Rock.FileName);
    private string RockInstallPath => Path.Combine(modelsRoot, "musica", RoFormerManifest.Rock.FileName);
    private static string? DeveloperRockPath => Environment.GetEnvironmentVariable("SLT_MUSIC_ROCK_PRECISION_ONNX");
    private string RockModelPath => DeveloperRockPath is { Length: > 0 } custom && Ready(custom, RoFormerManifest.Rock.Bytes)
        ? custom : !useLegacyRockPath || Ready(RockInstallPath, RoFormerManifest.Rock.Bytes) ? RockInstallPath : OldRockInstallPath;
    private static readonly SemaphoreSlim RoFormerSlot = new(1, 1);
    public static bool HasExperimentalRoFormer => MusicNative.HasComplexStft &&
        ExperimentalModelPath is { Length: > 0 } path && File.Exists(path);
    public static string ExperimentalRoFormerId => MusicRoFormer.Id;
    public static IReadOnlyList<MusicStemDefinition> ExperimentalRoFormerStems => MusicRoFormer.Stems;
    public static bool SupportsRoFormer => MusicNative.HasComplexStft;
    public static bool SupportsRockPrecision => MusicNative.HasRockPrecision && Environment.Is64BitProcess;
    public bool RockDownloaded => Ready(RockInstallPath, RoFormerManifest.Rock.Bytes) ||
        useLegacyRockPath && Ready(OldRockInstallPath, RoFormerManifest.Rock.Bytes);
    public bool RockReady => SupportsRockPrecision && Ready(RockModelPath, RoFormerManifest.Rock.Bytes);
    public static bool HasLocalRockPrecision => SupportsRockPrecision &&
        Ready(DeveloperRockPath ?? OldRockInstallPath, RoFormerManifest.Rock.Bytes);
    public const string RockProfile = "rock-precision-v1";
    public static string RockModelId => RoFormerManifest.Rock.Id;
    public static string RockModelSha256 => RoFormerManifest.Rock.Sha256;
    public static bool HasLocalRockGuitar => MusicRockGuitar.IsInstalled;
    public const string RockGuitarModelId = MusicRockGuitar.Id;
    public static bool HasRockDrumSpecialist => MusicRockSpecialists.Drums.IsInstalled;
    public static bool HasRockBackingSpecialist => MusicRockSpecialists.Vocals.IsInstalled;
    public static bool HasRockDuality => MusicRockDuality.IsInstalled;
    public static bool HasRockDuet => MusicRockDuet.IsInstalled;
    public static bool HasDryPaintGuitar => MusicRockDuet.Guitar.IsInstalled;
    public static string DryPaintGuitarId => MusicRockDuet.Guitar.Id;
    public const string RockDualityId = MusicRockDuality.Id;
    public const string RockDuetId = MusicRockDuet.Id;
    public static IReadOnlyList<MusicStemDefinition> RockDualityStems => MusicRockDuality.Stems;
    public static IReadOnlyList<MusicStemDefinition> RockGroupedVoiceStems => MusicRockDuality.GroupedStems;
    public static string RockDrumSpecialistId => MusicRockSpecialists.Drums.Id;
    public static string RockBackingSpecialistId => MusicRockSpecialists.Vocals.Id;
    public static IReadOnlyList<MusicStemDefinition> RockStems(bool splitVoice, bool splitGuitar = false) =>
        RockGuitarStems(RoFormerManifest.Rock.Stems(splitVoice), splitGuitar);

    public static long RockDownloadBytes => RoFormerManifest.Rock.Bytes;

    public Task DownloadRockAsync(HttpClient http, IProgress<double>? progress, CancellationToken token)
    {
        if (!SupportsRockPrecision)
            throw new ConversionException("model_missing", "O núcleo deste computador não oferece suporte ao Rock Precision.");
        var model = RoFormerManifest.Rock;
        return DownloadVerifiedAsync(http, RockInstallPath, model.Bytes, model.Sha256,
            $"https://converter.smellsliketech.com.br/modelos/{model.FileName}", progress, token);
    }

    public Task EnsureRockAsync(HttpClient http, IProgress<double>? progress, CancellationToken token) =>
        RockModelPath != RockInstallPath && RockReady
            ? Task.CompletedTask : DownloadRockAsync(http, progress, token);

    /// <summary>Baixa um modelo Dry Paint (vozes ou guitarra) do R2, conferindo tamanho e SHA-256.</summary>
    public Task DownloadRockSpecialistAsync(HttpClient http, string key, IProgress<double>? progress, CancellationToken token)
    {
        if (!SupportsRockPrecision)
            throw new ConversionException("model_missing", "O núcleo deste computador não oferece suporte ao Rock Precision.");
        var model = RockSpecialist(key) ?? throw new ArgumentOutOfRangeException(nameof(key));
        return DownloadVerifiedAsync(http, model.InstallPath, model.Bytes, model.Hash,
            $"https://converter.smellsliketech.com.br/modelos/{model.File}", progress, token);
    }

    /// <summary>Baixa o modelo Dry Paint só se ele ainda não estiver instalado em nenhuma das pastas conhecidas.</summary>
    public Task EnsureRockSpecialistAsync(HttpClient http, string key, IProgress<double>? progress, CancellationToken token) =>
        (RockSpecialist(key) ?? throw new ArgumentOutOfRangeException(nameof(key))).IsInstalled
            ? Task.CompletedTask : DownloadRockSpecialistAsync(http, key, progress, token);

    /// <summary>O modelo está instalado fora da pasta do Converter (Estúdio experimental ou variável de ambiente) e não é excluído daqui.</summary>
    public static bool HasRockSpecialistElsewhere(string key) =>
        RockSpecialist(key) is { IsInstalled: true } model && !Ready(model.InstallPath, model.Bytes);

    public static long RockSpecialistBytes(string key) => RockSpecialist(key)?.Bytes ?? 0;

    public static bool RockSpecialistDownloaded(string key) =>
        RockSpecialist(key) is { } specialist && Ready(specialist.InstallPath, specialist.Bytes);

    public async Task DeleteRockAsync(CancellationToken token, string? key = null)
    {
        var path = key is null ? RockInstallPath : (RockSpecialist(key) ??
            throw new ArgumentOutOfRangeException(nameof(key))).InstallPath;
        await ModelDownloads.WaitAsync(token);
        try
        {
            File.Delete(path);
            if (key is null && useLegacyRockPath) File.Delete(OldRockInstallPath);
        }
        finally { ModelDownloads.Release(); }
    }

    private static MusicRockDuet.Model? RockSpecialist(string key) => key switch
    {
        "dueto" => MusicRockDuet.Duet,
        "guitarra" => MusicRockDuet.Guitar,
        _ => null
    };

    private static IReadOnlyList<MusicStemDefinition> RockGuitarStems(IReadOnlyList<MusicStemDefinition> stems, bool splitGuitar) =>
        splitGuitar ? stems.SelectMany(stem => stem.Id == "guitarra" ? MusicRockGuitar.Stems : [stem]).ToArray() : stems;
    public bool ModelInstalled(bool roformer) => Ready(roformer ? RoFormerPath : ModelPath,
        roformer ? MusicRoFormer.Bytes : MusicSeparation.ModelBytes);

    public async Task DeleteModelAsync(bool roformer, CancellationToken token)
    {
        await ModelDownloads.WaitAsync(token);
        try { File.Delete(roformer ? RoFormerPath : ModelPath); }
        finally { ModelDownloads.Release(); }
    }

    public Task<IReadOnlyList<(MusicStemDefinition Stem, string Path)>> SeparateRoFormerAsync(
        string input, string outputFolder, int rate, IProgress<(string Stage, double Fraction)>? progress, CancellationToken token,
        bool refineHighs = false) => SeparateRoFormerModelAsync(input, outputFolder, rate, progress, token, refineHighs,
            RoFormerManifest.Legacy, ModelInstalled(true) ? RoFormerPath : ExperimentalModelPath, false, 0, null);

    public Task<IReadOnlyList<(MusicStemDefinition Stem, string Path)>> SeparateRockDualityAsync(
        string input, string outputFolder, int rate, IProgress<(string Stage, double Fraction)>? progress, CancellationToken token) =>
        SeparateRockDualityAsync(input, outputFolder, rate, progress, token, splitVoice: true);

    public async Task<IReadOnlyList<(MusicStemDefinition Stem, string Path)>> SeparateRockDualityAsync(
        string input, string outputFolder, int rate, IProgress<(string Stage, double Fraction)>? progress, CancellationToken token,
        bool splitVoice)
    {
        var stems = splitVoice ? RockDualityStems : RockGroupedVoiceStems;
        var work = Path.Combine(tempRoot, $"duality-{Guid.NewGuid():N}");
        Directory.CreateDirectory(work);
        var results = new List<(MusicStemDefinition Stem, string Path)>();
        try
        {
            progress?.Report(("Preparando o áudio", 0));
            var at44 = Path.Combine(work, "entrada.wav");
            await FfmpegAsync(["-hide_banner", "-nostdin", "-y", "-i", input, "-vn", "-ac", "2", "-ar", "44100", "-c:a", "pcm_f32le", at44], token);
            await RoFormerSlot.WaitAsync(token);
            try
            {
                progress?.Report(("Conferindo os pesos Duality", 0));
                using var session = await MusicRockDuality.OpenAsync(token);
                await Task.Run(() =>
                {
                    using var source = new MappedWavSource(at44);
                    var writers = new List<StreamingWavWriter>();
                    try
                    {
                        foreach (var stem in stems)
                            writers.Add(new StreamingWavWriter(Path.Combine(work, $"{stem.Id}.wav"), 2, MusicSeparation.ModelRate));
                        MusicRockDuality.Separate(source, session, writers, progress, token, splitVoice);
                    }
                    finally
                    {
                        foreach (var writer in writers) writer.Dispose();
                    }
                }, token);
            }
            finally { RoFormerSlot.Release(); }

            Directory.CreateDirectory(outputFolder);
            foreach (var stem in stems)
            {
                var output = Path.Combine(outputFolder, $"{stem.Id}-{Guid.NewGuid():N}.wav");
                results.Add((stem, output));
                await ResampleAsync(Path.Combine(work, $"{stem.Id}.wav"), output, rate, token);
            }
            return results;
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

    private sealed class VoiceProgress(IProgress<(string Stage, double Fraction)>? sink, double start, double finish)
        : IProgress<(string Stage, double Fraction)>
    {
        public void Report((string Stage, double Fraction) value) =>
            sink?.Report((value.Stage, start + (finish - start) * value.Fraction));
    }

    private static void SumVocalPair(string leadPath, string backingPath, string output, CancellationToken token)
    {
        using var lead = new MappedWavSource(leadPath);
        using var backing = new MappedWavSource(backingPath);
        using var writer = new StreamingWavWriter(output, 2, MusicSeparation.ModelRate);
        const int block = 16384;
        float[][] pair = [new float[block], new float[block]];
        var extra = new float[block];
        for (long start = 0; start < lead.Frames; start += block)
        {
            token.ThrowIfCancellationRequested();
            int count = (int)Math.Min(block, lead.Frames - start);
            for (int c = 0; c < 2; ++c)
            {
                lead.Copy(c, start, count, pair[c]);
                backing.Copy(c, start, count, extra);
                for (int i = 0; i < count; ++i) pair[c][i] += extra[i];
            }
            writer.Write(pair, 0, count);
        }
    }

    private static void SplitDuetPair(string work, CancellationToken token,
        IProgress<(string Stage, double Fraction)>? progress)
    {
        var guide = Path.Combine(work, "voz_principal-44k.wav");
        var originalBacking = Path.Combine(work, "backing_vocal-44k.wav");
        var grouped = Path.Combine(work, "vozes-dueto.wav");
        var lead = Path.Combine(work, "lead-dueto.wav");
        var backing = Path.Combine(work, "backing-dueto.wav");
        SumVocalPair(guide, originalBacking, grouped, token);
        MusicRockDuet.Separate(grouped, guide, lead, backing, token, progress);
        File.Move(lead, guide, true);
        File.Move(backing, originalBacking, true);
    }

    public Task<IReadOnlyList<(MusicStemDefinition Stem, string Path)>> SeparateRockPrecisionAsync(
        string input, string outputFolder, int rate, IProgress<(string Stage, double Fraction)>? progress, CancellationToken token,
        int strength = 2, bool splitVoice = true, bool refineHighs = false, IDictionary<string, string>? presence = null,
        bool splitGuitar = false, bool useDrumSpecialist = false, bool useBackingSpecialist = false, bool useVocalDuet = false)
    {
        if (!RockUsable)
            throw new ConversionException("model_missing", "Configure os pesos verificados do Rock Precision para o ensaio local.");
        if (strength is < 0 or > 3)
            throw new ConversionException("invalid_profile", "Intensidade da recuperação de bateria inválida.");
        return SeparateRoFormerModelAsync(input, outputFolder, rate, progress, token, refineHighs,
            RoFormerManifest.Rock, RockModelPath, splitVoice, strength, presence, splitGuitar, useDrumSpecialist, useBackingSpecialist, useVocalDuet);
    }

    private async Task<IReadOnlyList<(MusicStemDefinition Stem, string Path)>> SeparateRoFormerModelAsync(
        string input, string outputFolder, int rate, IProgress<(string Stage, double Fraction)>? progress, CancellationToken token,
        bool refineHighs, RoFormerManifest manifest, string? model, bool splitVoice, int strength, IDictionary<string, string>? presence,
        bool splitGuitar = false, bool useDrumSpecialist = false, bool useBackingSpecialist = false, bool useVocalDuet = false)
    {
        if (UsesRemote)
            return await SeparateRemotelyAsync(input, outputFolder, rate, progress, token, refineHighs, manifest, splitVoice, strength, presence, splitGuitar, useVocalDuet && splitVoice);
        if (!MusicNative.HasComplexStft || string.IsNullOrEmpty(model) || !File.Exists(model))
            throw new ConversionException("model_missing", "O RoFormer experimental não está instalado.");
        progress?.Report(("Conferindo o modelo RoFormer", 0));
        await using var modelFile = File.OpenRead(model);
        if (modelFile.Length != manifest.Bytes ||
            Convert.ToHexStringLower(await SHA256.HashDataAsync(modelFile, token)) != manifest.Sha256)
            throw new ConversionException("model_mismatch", "O arquivo do RoFormer não confere com o SHA-256 esperado.");
        var dryPaintGuitar = splitGuitar && HasDryPaintGuitar;
        var guitarModel = splitGuitar && !dryPaintGuitar ? await MusicRockGuitar.LoadAsync(token) : null;
        var drumModel = useDrumSpecialist && strength > 0 ? await MusicRockSpecialists.Drums.LoadAsync(token) : null;
        useVocalDuet &= splitVoice;
        var backingModel = useBackingSpecialist && splitVoice && !useVocalDuet
            ? await MusicRockSpecialists.Vocals.LoadAsync(token) : null;
        var roformerEnd = useVocalDuet || dryPaintGuitar ? .55 : 1;
        var voiceEnd = dryPaintGuitar && useVocalDuet ? .8 : dryPaintGuitar ? roformerEnd : 1;

        var stems = manifest.Stems(splitVoice);
        var firstStems = backingModel is null ? stems : manifest.Stems(false);
        var initialDrumRecovery = useDrumSpecialist ? 0 : strength;
        var work = Path.Combine(tempRoot, $"separacao-{Guid.NewGuid():N}");
        Directory.CreateDirectory(work);
        var results = new List<(MusicStemDefinition Stem, string Path)>();
        var entered = false;
        try
        {
            progress?.Report(("Preparando o áudio", 0));
            var at44 = Path.Combine(work, "entrada.wav");
            await FfmpegAsync(["-hide_banner", "-nostdin", "-y", "-i", input, "-vn", "-ac", "2", "-ar", "44100", "-c:a", "pcm_f32le", at44], token);
            progress?.Report(("Aguardando o motor RoFormer", 0));
            await RoFormerSlot.WaitAsync(token);
            entered = true;
            await Task.Run(() =>
            {
                using (var source = new MappedWavSource(at44))
                {
                    var writers = new List<StreamingWavWriter>();
                    try
                    {
                        foreach (var stem in firstStems)
                            writers.Add(new StreamingWavWriter(Path.Combine(work, $"{stem.Id}-44k.wav"), 2, MusicSeparation.ModelRate));
                        MusicRoFormer.Separate(source, model, writers, firstStems, manifest, initialDrumRecovery,
                            new VoiceProgress(progress, 0, roformerEnd), token);
                    }
                    finally
                    {
                        foreach (var writer in writers) writer.Dispose();
                    }
                }
                if (refineHighs)
                {
                    progress?.Report(("Refinando os agudos", roformerEnd));
                    RefineHighs(firstStems.Select(st => Path.Combine(work, $"{st.Id}-44k.wav")).ToList(), MusicSeparation.ModelRate, token);
                }
                if (drumModel is not null)
                {
                    progress?.Report(("Separando bateria da mistura com SCNet", roformerEnd));
                    var prediction = Path.Combine(work, "bateria-scnet.wav");
                    MusicRockSpecialists.Extract(at44, prediction, MusicRockSpecialists.Drums, drumModel, token);
                    var blend = strength switch { 1 => 0.5f, 2 => 0.75f, _ => 1f };
                    MusicRockSpecialists.ReplaceDrums(Path.Combine(work, "bateria-44k.wav"), Path.Combine(work, "outros-44k.wav"),
                        prediction, blend, token);
                }
                if (backingModel is not null)
                {
                    progress?.Report(("Separando vozes com UVR Karaoke", 1));
                    var vocals = Path.Combine(work, "vozes-44k.wav");
                    var lead = Path.Combine(work, "voz_principal-44k.wav");
                    MusicRockSpecialists.Extract(vocals, lead, MusicRockSpecialists.Vocals, backingModel, token);
                    MusicRockSpecialists.Complement(vocals, lead, Path.Combine(work, "backing_vocal-44k.wav"), token);
                }
                if (useVocalDuet)
                    SplitDuetPair(work, token, new VoiceProgress(progress, roformerEnd, voiceEnd));
                if (presence is not null)
                {
                    using var reference = new MappedWavSource(at44);
                    foreach (var stem in stems.Where(s => s.Id is "piano" or "backing_vocal"))
                    {
                        using var leaf = new MappedWavSource(Path.Combine(work, $"{stem.Id}-44k.wav"));
                        presence[stem.Id] = ClassifyRockPresence(reference, leaf, token);
                    }
                }
                if (guitarModel is not null)
                {
                    progress?.Report(("Dividindo guitarra base e solo · experimental", 1));
                    MusicRockGuitar.Separate(Path.Combine(work, "guitarra-44k.wav"),
                        Path.Combine(work, "guitarra_base-44k.wav"), Path.Combine(work, "guitarra_solo-44k.wav"), guitarModel, token);
                }
                if (dryPaintGuitar)
                    MusicRockDuet.SeparateGuitar(Path.Combine(work, "guitarra-44k.wav"), Path.Combine(work, "guitarra_base-44k.wav"),
                        Path.Combine(work, "guitarra_solo-44k.wav"), token, new VoiceProgress(progress, voiceEnd, 1));
            }, token);
            RoFormerSlot.Release();
            entered = false;

            Directory.CreateDirectory(outputFolder);
            foreach (var stem in RockGuitarStems(stems, splitGuitar))
            {
                progress?.Report(($"Voltando {stem.Label} à taxa do projeto", 1));
                var output = Path.Combine(outputFolder, $"{stem.Id}-{Guid.NewGuid():N}.wav");
                results.Add((stem, output));
                await ResampleAsync(Path.Combine(work, $"{stem.Id}-44k.wav"), output, rate, token);
            }
            return results;
        }
        catch
        {
            foreach (var (_, path) in results) File.Delete(path);
            throw;
        }
        finally
        {
            if (entered) RoFormerSlot.Release();
            try { Directory.Delete(work, true); } catch (IOException) { }
        }
    }

    private static string ClassifyRockPresence(MappedWavSource reference, MappedWavSource leaf, CancellationToken token)
    {
        const int window = 44100 / 4;
        var buffers = Enumerable.Range(0, 4).Select(_ => new float[window]).ToArray();
        if (reference.Frames != leaf.Frames) throw new InvalidDataException("Faixa separada com duração divergente.");
        uint state = 0;
        for (long start = 0; start < leaf.Frames && state < 2; start += window)
        {
            token.ThrowIfCancellationRequested();
            var n = (int)Math.Min(window, leaf.Frames - start);
            reference.Copy(0, start, n, buffers[0]); reference.Copy(1, start, n, buffers[1]);
            leaf.Copy(0, start, n, buffers[2]); leaf.Copy(1, start, n, buffers[3]);
            state = Math.Max(state, MusicNative.ClassifyRockPresence(buffers[0].AsSpan(0, n), buffers[1].AsSpan(0, n),
                buffers[2].AsSpan(0, n), buffers[3].AsSpan(0, n)));
        }
        return state switch { 0 => "likely_absent", 1 => "uncertain", _ => "present" };
    }

    public bool ModelReady => ModelInstalled(false);
    private static bool Ready(string path, long bytes) => new FileInfo(path) is { Exists: true } info && info.Length == bytes;

    private static Task<bool> VerifyModelAsync(string path, CancellationToken token, bool roformer = false) =>
        VerifyAsync(path, roformer ? MusicRoFormer.Bytes : MusicSeparation.ModelBytes, roformer ? MusicRoFormer.Sha256 : MusicSeparation.ModelSha256, token);

    private static async Task<bool> VerifyAsync(string path, long bytes, string sha256, CancellationToken token)
    {
        if (!File.Exists(path)) return false;
        await using var file = File.OpenRead(path);
        return file.Length == bytes && Convert.ToHexStringLower(await SHA256.HashDataAsync(file, token)) == sha256;
    }

    /// <summary>O Apollo do restaurador (reparo de compressão por IA), baixado à parte como os de separação.</summary>
    public string ApolloPath => Path.Combine(modelsRoot, "musica", MusicApollo.FileName);
    public bool ApolloInstalled => Ready(ApolloPath, MusicApollo.Bytes);
    public static long ApolloBytes => MusicApollo.Bytes;
    public static string ApolloAttribution => MusicApollo.Attribution;

    public Task EnsureApolloAsync(HttpClient http, IProgress<double>? progress, CancellationToken token) =>
        DownloadVerifiedAsync(http, ApolloPath, MusicApollo.Bytes, MusicApollo.Sha256, MusicApollo.Url, progress, token);

    public async Task DeleteApolloAsync(CancellationToken token)
    {
        await ModelDownloads.WaitAsync(token);
        try { File.Delete(ApolloPath); }
        finally { ModelDownloads.Release(); }
    }

    /// <summary>Baixa o modelo na primeira vez e confere o SHA-256 antes de usar.</summary>
    public Task EnsureModelAsync(HttpClient http, IProgress<double>? progress, CancellationToken token, bool roformer = false) =>
        DownloadVerifiedAsync(http, roformer ? RoFormerPath : ModelPath, roformer ? MusicRoFormer.Bytes : MusicSeparation.ModelBytes,
            roformer ? MusicRoFormer.Sha256 : MusicSeparation.ModelSha256,
            roformer ? $"https://converter.smellsliketech.com.br/modelos/{MusicRoFormer.FileName}" : MusicSeparation.ModelUrl, progress, token);

    private static async Task DownloadVerifiedAsync(HttpClient http, string path, long bytes, string sha256, string url,
        IProgress<double>? progress, CancellationToken token)
    {
        var temp = path + $".{Guid.NewGuid():N}.baixando";
        await ModelDownloads.WaitAsync(token);
        try
        {
            if (await VerifyAsync(path, bytes, sha256, token)) return;
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            using var response = await http.GetAsync(url, HttpCompletionOption.ResponseHeadersRead, token);
            response.EnsureSuccessStatusCode();
            using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
            await using (var input = await response.Content.ReadAsStreamAsync(token))
            await using (var output = File.Create(temp))
            {
                var buffer = new byte[1 << 16];
                long received = 0;
                int read;
                while ((read = await input.ReadAsync(buffer, token)) > 0)
                {
                    received += read;
                    if (received > bytes)
                        throw new ConversionException("model_mismatch", "O modelo baixado é maior que o esperado.");
                    await output.WriteAsync(buffer.AsMemory(0, read), token);
                    hash.AppendData(buffer, 0, read);
                    progress?.Report(received / (double)bytes);
                }
                if (received != bytes || Convert.ToHexStringLower(hash.GetHashAndReset()) != sha256)
                    throw new ConversionException("model_mismatch", "O modelo baixado não confere e foi descartado.");
            }
            for (var attempt = 0; ; attempt++)
            {
                token.ThrowIfCancellationRequested();
                try
                {
                    File.Move(temp, path, overwrite: true);
                    break;
                }
                catch (IOException e) when ((e.HResult & 0xffff) is 32 or 33 && attempt < 10)
                {
                    await Task.Delay(TimeSpan.FromMilliseconds(500), token);
                }
            }
        }
        finally
        {
            try { File.Delete(temp); }
            catch (IOException e) when ((e.HResult & 0xffff) is 32 or 33) { }
            finally { ModelDownloads.Release(); }
        }
    }

    /// <summary>
    /// Separa um WAV da taxa do projeto: converte para 44,1 kHz, roda o modelo em trechos
    /// (memoria limitada), escreve uma faixa por WAV e volta para a taxa do projeto.
    /// Devolve os caminhos, na ordem do modo.
    /// </summary>
    public async Task<IReadOnlyList<(MusicStemDefinition Stem, string Path)>> SeparateAsync(string input, string outputFolder, string mode, int rate, IProgress<(string Stage, double Fraction)>? progress, CancellationToken token, bool refined = false)
    {
        if (!await VerifyModelAsync(ModelPath, token))
            throw new ConversionException("model_mismatch", "O modelo de separação está ausente ou não confere.");
        var work = Path.Combine(tempRoot, $"separacao-{Guid.NewGuid():N}");
        Directory.CreateDirectory(work);
        try
        {
            progress?.Report(("Preparando o áudio", 0));
            var at44 = Path.Combine(work, "entrada.wav");
            await FfmpegAsync(["-hide_banner", "-nostdin", "-y", "-i", input, "-ac", "2", "-ar", "44100", "-c:a", "pcm_f32le", at44], token);
            var definition = MusicSeparation.Mode(mode) ?? throw new ConversionException("invalid_mode", "Modo de separação desconhecido.");
            using var options = new SessionOptions { GraphOptimizationLevel = GraphOptimizationLevel.ORT_ENABLE_ALL, IntraOpNumThreads = Core.Jobs.InferenceProcessors.InferenceThreads() };
            using var session = new InferenceSession(ModelPath, options);

            async Task Pass(string wav, string folder, double from, double span, string stage)
            {
                Directory.CreateDirectory(folder);
                using var source = new MappedWavSource(wav);
                var writers = definition.Stems.Select(s => new StreamingWavWriter(Path.Combine(folder, $"{s.Id}-44k.wav"), 2, MusicSeparation.ModelRate)).ToArray();
                var pending = definition.Stems.Select(_ => new float[2][]).ToArray();
                try
                {
                    await MusicSeparation.SeparateAsync(source.Frames, source.Channels,
                        (c, start, n, destination) => source.Copy(c, start, n, destination),
                        (magnitude, ct) => Task.Run(() =>
                        {
                            var tensor = new DenseTensor<float>(magnitude, [1, 2, MusicSeparation.FramesPerChunk, MusicSeparation.Bands]);
                            using var outputs = session.Run([NamedOnnxValue.CreateFromTensor("magnitude", tensor)]);
                            return outputs.First().AsTensor<float>().ToArray();
                        }, ct),
                        (stem, channel, start, samples, n) =>
                        {
                            // A faixa chega canal por canal: guarda o esquerdo e escreve quando vier o direito.
                            var copy = samples[..n];
                            pending[stem][channel] = copy;
                            if (channel == 1)
                            {
                                writers[stem].Write([pending[stem][0], copy], 0, n);
                                pending[stem] = new float[2][];
                            }
                        },
                        mode, new Progress<double>(f => progress?.Report((stage, from + span * f))), token, refined);
                }
                finally
                {
                    foreach (var writer in writers) writer.Dispose();
                }
            }

            await Pass(at44, work, 0, 1, "Separando as faixas");

            Directory.CreateDirectory(outputFolder);
            var results = new List<(MusicStemDefinition, string)>();
            foreach (var stem in definition.Stems)
            {
                progress?.Report(($"Voltando {stem.Label} à taxa do projeto", 1));
                var output = Path.Combine(outputFolder, $"{stem.Id}-{Guid.NewGuid():N}.wav");
                await ResampleAsync(Path.Combine(work, $"{stem.Id}-44k.wav"), output, rate, token);
                results.Add((stem, output));
            }

            return results;
        }
        finally
        {
            try { Directory.Delete(work, true); } catch (IOException) { }
        }
    }

    /// <summary>Reducao de ruido offline num WAV do projeto; escreve um WAV novo (estereo).</summary>
    public static Task ReduceNoiseAsync(string input, string output, int rate, CancellationToken token) => Task.Run(() =>
    {
        using var source = new MappedWavSource(input);
        using var writer = new StreamingWavWriter(output, 2, rate);
        float[]? leftPart = null;
        MusicSeparation.ReduceNoise(source.Frames, source.Channels,
            (c, start, n, destination) => source.Copy(c, start, n, destination),
            (c, start, samples, n) =>
            {
                token.ThrowIfCancellationRequested();
                if (c == 0) leftPart = samples[..n];
                else writer.Write([leftPart!, samples[..n]], 0, n);
            });
    }, token);

    public static Task RestoreStemAsync(string input, string output, int rate, string instrument, int intensity,
        CancellationToken token) => Task.Run(() =>
    {
        using var source = new MappedWavSource(input);
        var profile = instrument switch { "vozes" => 0u, "bateria" => 1u, "baixo" => 2u, _ => 3u };
        using var restorer = new MusicNative.Restorer((uint)rate, profile, intensity);
        var temp = output + ".restaurando";
        var left = new float[65536];
        var right = new float[left.Length];
        try
        {
            using (var writer = new StreamingWavWriter(temp, 2, rate))
            {
                for (long i = 0; i < source.Frames; i += left.Length)
                {
                    token.ThrowIfCancellationRequested();
                    var n = (int)Math.Min(left.Length, source.Frames - i);
                    source.Copy(0, i, n, left);
                    source.Copy(1, i, n, right);
                    restorer.Process(left.AsSpan(0, n), right.AsSpan(0, n));
                    writer.Write([left, right], 0, n);
                }
            }
            using var processed = new MappedWavSource(temp);
            using var final = new StreamingWavWriter(output, 2, rate);
            var gain = restorer.Gain;
            for (long i = 0; i < processed.Frames; i += left.Length)
            {
                token.ThrowIfCancellationRequested();
                var n = (int)Math.Min(left.Length, processed.Frames - i);
                processed.Copy(0, i, n, left);
                processed.Copy(1, i, n, right);
                for (var j = 0; j < n; j++) { left[j] *= gain; right[j] *= gain; }
                final.Write([left, right], 0, n);
            }
        }
        catch { File.Delete(output); throw; }
        finally { File.Delete(temp); }
    }, token);
}
