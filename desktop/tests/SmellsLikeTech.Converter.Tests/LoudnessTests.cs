using System.Text.Json;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Abstractions;
using SmellsLikeTech.Converter.Core.Jobs;
using SmellsLikeTech.Converter.Core.Media;
using SmellsLikeTech.Converter.Core.Operations;
using SmellsLikeTech.Converter.Core.Options;
using SmellsLikeTech.Converter.Core.Queue;
using SmellsLikeTech.Converter.Engine.FFmpeg;
using SmellsLikeTech.Converter.Infrastructure.Execution;
using SmellsLikeTech.Converter.Infrastructure.Storage;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>"Deixar todas no mesmo volume": as contas e o resultado com o FFmpeg de verdade. Nada é tocado.</summary>
public sealed class LoudnessTests : IDisposable
{
    private readonly string root = Path.Combine(Path.GetTempPath(), "slt-volume-" + Guid.NewGuid().ToString("N"));
    private readonly ProcessRunner runner = new();
    private readonly string? ffmpeg = ExecutableGuard.Locate("ffmpeg"), ffprobe = ExecutableGuard.Locate("ffprobe");

    public LoudnessTests() => Directory.CreateDirectory(root);

    [Fact]
    public void Plan_UsesOneGainAndLimitsOnlyWhenNeeded()
    {
        Assert.Equal("volume=-5.00dB", LoudnessPlan.Filter(LoudnessPlan.Gain(-9, -14), 0.5, 44_100));
        Assert.Contains("alimiter=limit=0.8913", LoudnessPlan.Filter(LoudnessPlan.Gain(-24, -14), -3, 44_100));
        Assert.Equal(LoudnessPlan.MaximumGain, LoudnessPlan.Gain(-60, -14));
        Assert.Null(LoudnessPlan.Read("""{ "input_i" : "-inf", "input_tp" : "-inf" }"""));
        Assert.Throws<ConversionException>(() => LoudnessPlan.Read("nada"));
        Assert.Equal("mp3", LoudnessPlan.Extension(new(), "a.MP3"));
        Assert.Equal("m4a", LoudnessPlan.Extension(new(), "a.wma"));
        Assert.Throws<ConversionException>(() => new AudioNormalizeOptions { TargetLufs = -3 }.Validate());
        Assert.IsType<AudioNormalizeOptions>(JobOptionsJson.Deserialize(JobOptionsJson.Serialize(new AudioNormalizeOptions())));
    }

    /// <summary>Os casos de packages/converter-core/volume-igual-casos.json saem da regra em JS e valem nos três aplicativos.</summary>
    [Fact]
    public void Matches_Shared_Cases()
    {
        var folder = AppContext.BaseDirectory;
        string At(string path) => Path.Combine(path, "packages", "converter-core", "volume-igual-casos.json");
        while (!File.Exists(At(folder))) folder = Path.GetDirectoryName(folder) ?? throw new InvalidOperationException("Casos não encontrados.");
        var cases = JsonDocument.Parse(File.ReadAllText(At(folder))).RootElement;
        foreach (var c in cases.GetProperty("filtros").EnumerateArray())
            Assert.Equal(c.GetProperty("filtro").GetString(),
                LoudnessPlan.Filter(LoudnessPlan.Gain(c.GetProperty("lufs").GetDouble(), c.GetProperty("alvo").GetDouble()), c.GetProperty("pico").GetDouble(), c.GetProperty("taxa").GetInt32()));
        foreach (var c in cases.GetProperty("completar").EnumerateArray())
        {
            double Number(string name) => c.GetProperty(name).GetDouble();
            Assert.Equal(Number("novo"), LoudnessPlan.Complete(Number("ganho"), Number("lufs"), Number("pico"), Number("depois"), Number("alvo")), 5);
        }
        foreach (var c in cases.GetProperty("relatorios").EnumerateArray())
        {
            var expected = c.GetProperty("medida");
            (double, double)? value = expected.ValueKind == JsonValueKind.Null ? null : (expected.GetProperty("lufs").GetDouble(), expected.GetProperty("pico").GetDouble());
            Assert.Equal(value, LoudnessPlan.Read(c.GetProperty("log").GetString()!));
        }
        foreach (var c in cases.GetProperty("extensoes").EnumerateArray())
            Assert.Equal(c.GetProperty("saida").GetString(), LoudnessPlan.Extension(new() { OutputFormat = c.GetProperty("formato").GetString()! }, $"a.{c.GetProperty("extensao").GetString()}"));
        foreach (var c in cases.GetProperty("bitrates").EnumerateArray())
            Assert.Contains($"{c.GetProperty("kbps").GetInt32()}k", LoudnessPlan.Encoding("mp3", null, c.GetProperty("origem").GetInt64() is > 0 and var source ? source * 1000 : null));
        foreach (var c in cases.GetProperty("pastas").EnumerateArray().Where(c => c.GetProperty("pasta").GetString() != ""))
        {
            var chosen = Path.Combine(root, c.GetProperty("pasta").GetString()!);
            Assert.Equal(c.GetProperty("lugar").GetString(),
                SmellsLikeTech.Converter.Core.Batch.BatchFolder.RelativeOutput(chosen, Path.Combine(chosen, c.GetProperty("dentro").GetString()!), c.GetProperty("mesmoVolume").GetBoolean()).Replace('\\', '/'));
        }
    }

    /// <summary>Só batidas secas: o limitador come tanto volume que uma correção não chega ao alvo.</summary>
    [Fact]
    public async Task DryBeats_ReachTheTarget()
    {
        if (ffmpeg is null || ffprobe is null) return;
        var source = Path.Combine(root, "batidas.wav");
        await FfmpegAsync("-f", "lavfi", "-i", "aevalsrc='0.8*exp(-40*mod(t\\,1))*sin(2*PI*90*t)|0.8*exp(-40*mod(t\\,1))*sin(2*PI*90*t)':s=44100:d=12", source);
        Assert.InRange((await MeasureAsync(await NormalizeAsync(source))).Loudness, -14.9, -13.5);
    }

    [Fact]
    public async Task Mono_SoundsAsLoudAsStereo()
    {
        if (ffmpeg is null || ffprobe is null) return;
        async Task<double> StereoLoudnessAsync(int channels)
        {
            var source = Path.Combine(root, $"tom-{channels}.wav");
            await FfmpegAsync("-f", "lavfi", "-i", "sine=frequency=1000:duration=8", "-af", "volume=-6dB", "-ac", $"{channels}", source);
            var stereo = Path.Combine(root, $"estereo-{channels}.wav");
            await FfmpegAsync("-i", await NormalizeAsync(source), "-af", channels == 1 ? "pan=stereo|c0=c0|c1=c0" : "anull", stereo);
            return (await MeasureAsync(stereo)).Loudness;
        }
        Assert.Equal(await StereoLoudnessAsync(2), await StereoLoudnessAsync(1), 0.5);
    }

    [Fact]
    public void LongJobs_AreNotStoppedByTheShortLimit()
    {
        var settings = new QueueSettings();
        Assert.Equal(TimeSpan.FromHours(24), settings.TimeoutFor(new DubbingOptions()));
        Assert.Equal(TimeSpan.FromHours(24), settings.TimeoutFor(new VideoConvertOptions { Remote = true }));
        Assert.Equal(settings.JobTimeout, settings.TimeoutFor(new VideoConvertOptions()));
    }

    [Theory]
    [InlineData("mp3", "0.12")]   // baixa
    [InlineData("mp3", "0.9")]    // alta
    [InlineData("flac", "0.1")]
    [InlineData("m4a", "0.5")]
    [InlineData("ogg", "0.1")]
    [InlineData("opus", "0.4")]
    [InlineData("wav", "0.15")]
    public async Task Music_EndsAtTheSameLoudness(string extension, string level)
    {
        if (ffmpeg is null || ffprobe is null) return;
        var source = Path.Combine(root, $"musica-{level}.{extension}");
        // Batidas fortes sobre um tom: picos bem acima do volume médio, como numa música.
        await FfmpegAsync("-f", "lavfi", "-i", $"aevalsrc='{level}*(0.25*sin(2*PI*330*t)+0.75*exp(-18*mod(t\\,0.5))*sin(2*PI*90*t))|{level}*0.3*sin(2*PI*440*t)':s=44100:d=12",
            "-metadata", "title=Teste de volume", "-metadata", "REPLAYGAIN_TRACK_GAIN=-9 dB", source);
        var before = await MeasureAsync(source);

        var output = await NormalizeAsync(source);

        Assert.Equal(extension, Path.GetExtension(output).TrimStart('.'));
        var after = await MeasureAsync(output);
        Assert.InRange(after.Loudness, -14.8, -13.2);
        Assert.True(after.Peak <= 0.3, $"pico {after.Peak}");
        Assert.NotInRange(before.Loudness, -14.8, -13.2);
        var tags = (await runner.RunAsync(new CommandSpec(ffprobe, ["-v", "error", "-show_entries", "format_tags:stream_tags", output]), root, root, cancellationToken: default)).StandardOutput;
        if (extension != "wav") Assert.Contains("Teste de volume", tags);
        Assert.DoesNotContain("-9 dB", tags);
    }

    [Fact]
    public async Task Cover_IsKept()
    {
        if (ffmpeg is null || ffprobe is null) return;
        var source = Path.Combine(root, "com-capa.mp3");
        await FfmpegAsync("-f", "lavfi", "-i", "sine=frequency=330:duration=6", "-f", "lavfi", "-i", "color=red:size=300x300:d=1",
            "-map", "0:a", "-map", "1:v", "-frames:v", "1", "-c:v", "mjpeg", "-disposition:v", "attached_pic", "-id3v2_version", "3", source);
        var output = await NormalizeAsync(source);
        var streams = (await runner.RunAsync(new CommandSpec(ffprobe, ["-v", "error", "-show_entries", "stream=codec_name:stream_disposition=attached_pic", output]), root, root, cancellationToken: default)).StandardOutput;
        Assert.Contains("mjpeg", streams);
        Assert.Contains("attached_pic=1", streams);
    }

    [Fact]
    public async Task Silence_IsCopiedWithoutNoise()
    {
        if (ffmpeg is null || ffprobe is null) return;
        var source = Path.Combine(root, "silencio.wav");
        await FfmpegAsync("-f", "lavfi", "-i", "anullsrc=r=44100:cl=stereo", "-t", "3", source);
        Assert.True((await MeasureAsync(await NormalizeAsync(source))).Loudness <= -70);
    }

    private FfmpegOptions Options => FfmpegOptions.Resolve(ffmpeg!, ffprobe!, [], HardwareAcceleration.Cpu);

    private async Task<string> NormalizeAsync(string source)
    {
        var options = Options;
        var inspector = new FfprobeInspector(() => options, runner);
        var engine = new FfmpegEngine(() => options, runner, inspector, new Quiet());
        using var workspace = JobWorkspace.Create(Path.Combine(root, "temp"), Guid.NewGuid());
        var job = new ConversionJob { Options = new AudioNormalizeOptions(), InputPath = source, OutputDirectory = root };
        Assert.True(engine.CanExecute(job.Options.Operation));
        var result = Assert.Single((await engine.ExecuteAsync(new EngineContext(job, workspace, new Quiet()), default)).OutputFiles);
        var kept = Path.Combine(root, "saida-" + Guid.NewGuid().ToString("N") + Path.GetExtension(result));
        File.Copy(result, kept);
        return kept;
    }

    private async Task<(double Loudness, double Peak)> MeasureAsync(string path)
    {
        var result = await runner.RunAsync(FfmpegCommandPlanner.MeasureLoudness(Options, path, "anull"), root, root, cancellationToken: default);
        Assert.Equal(0, result.ExitCode);
        return LoudnessPlan.Read(result.StandardError) ?? (-99, -99);
    }

    private async Task FfmpegAsync(params string[] arguments)
    {
        var result = await runner.RunAsync(new CommandSpec(ffmpeg!, ["-hide_banner", "-loglevel", "error", "-y", .. arguments]), root, root, cancellationToken: default);
        Assert.True(result.ExitCode == 0, result.StandardError);
    }

    private sealed class Quiet : IProgress<JobProgress>, IConverterLog
    {
        public void Report(JobProgress value) { }
        public void Write(LogChannel channel, string message) { }
        public void Error(string code, string message, Exception? exception = null) { }
    }

    public void Dispose()
    {
        try { Directory.Delete(root, recursive: true); } catch (IOException) { }
    }
}
