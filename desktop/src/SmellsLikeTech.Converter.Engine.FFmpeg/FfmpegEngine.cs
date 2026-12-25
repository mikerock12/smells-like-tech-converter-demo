using System.Text.Json.Nodes;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Abstractions;
using SmellsLikeTech.Converter.Core.Jobs;
using SmellsLikeTech.Converter.Core.Media;
using SmellsLikeTech.Converter.Core.Operations;
using SmellsLikeTech.Converter.Core.Options;
using SmellsLikeTech.Converter.Core.Remote;
using SmellsLikeTech.Converter.Infrastructure.Execution;

namespace SmellsLikeTech.Converter.Engine.FFmpeg;

/// <summary>
/// Motor de video e audio. Cobre converter, comprimir, mudar resolucao/proporcao,
/// video para audio, GIF e extracao de quadros.
/// </summary>
public sealed class FfmpegEngine(
    Func<FfmpegOptions> optionsAccessor,
    ProcessRunner processRunner,
    FfprobeInspector inspector,
    IConverterLog log,
    IRemoteMotor? remote = null) : IConversionEngine
{
    public string Name => "FFmpeg";

    public bool CanExecute(string operation) => operation is
        OperationIds.VideoConvert
        or OperationIds.VideoExtractAudio
        or OperationIds.VideoToGif
        or OperationIds.VideoToFrames
        or OperationIds.AudioConvert
        or OperationIds.AudioNormalize;

    public async Task<EngineResult> ExecuteAsync(EngineContext context, CancellationToken cancellationToken)
    {
        var job = context.Job;
        var inputPath = job.InputPath
            ?? throw new ConversionException("missing_input", "Esta operação precisa de um arquivo de entrada.");

        context.Progress.Report(JobProgress.Step(JobStage.Probing));
        var info = job.Input ?? await inspector.InspectAsync(inputPath, cancellationToken);
        var engine = optionsAccessor();

        return job.Options switch
        {
            VideoConvertOptions options => await ConvertVideoAsync(context, engine, inputPath, info, options, cancellationToken),
            ExtractAudioOptions options => await ExtractAudioAsync(context, engine, inputPath, info, options, cancellationToken),
            AudioConvertOptions options => await ConvertAudioAsync(context, engine, inputPath, info, options, cancellationToken),
            AudioNormalizeOptions options => await NormalizeAsync(context, engine, inputPath, info, options, cancellationToken),
            VideoToGifOptions options => await ToGifAsync(context, engine, inputPath, info, options, cancellationToken),
            VideoToFramesOptions options => await ToFramesAsync(context, engine, inputPath, info, options, cancellationToken),
            _ => throw new ConversionException("operation_not_available", "Operação não suportada pelo motor FFmpeg.")
        };
    }

    private async Task<EngineResult> ConvertVideoAsync(
        EngineContext context,
        FfmpegOptions engine,
        string inputPath,
        MediaInfo info,
        VideoConvertOptions options,
        CancellationToken cancellationToken)
    {
        if (!info.HasVideo)
        {
            throw new ConversionException("video_stream_not_found", "O arquivo não contém uma faixa de vídeo.");
        }

        var output = context.Workspace.OutputPath($"result.{options.OutputExtension}");
        var command = FfmpegCommandPlanner.ConvertVideo(engine, inputPath, output, options, info);
        var total = EffectiveDuration(info, options.TrimStart, options.TrimDuration, options.Speed);

        if (options.Remote)
        {
            // A placa da máquina primeiro; se ela não tiver o codificador, o processador dela.
            var gpu = engine with { AvailableEncoders = ["h264_nvenc", "hevc_nvenc", "av1_nvenc"] };
            var attempts = new[] { HardwareAcceleration.Nvidia, HardwareAcceleration.Cpu }
                .Select(a => FfmpegCommandPlanner.ConvertVideo(gpu, inputPath, output, options with { Acceleration = a }, info));
            // VP9 e cópia não têm versão da placa: as duas tentativas saem iguais.
            await RunRemoteAsync(context, inputPath, output, total, [.. attempts.DistinctBy(a => string.Join('\n', a.Arguments))], null, cancellationToken);
            return new EngineResult([output], DescribeResult(info, output, $"{options.Summary()} · {remote!.Name}"));
        }

        await RunAsync(context, command, total, JobStage.Encoding, cancellationToken);
        return new EngineResult([output], DescribeResult(info, output, options.Summary()));
    }

    private async Task<EngineResult> ExtractAudioAsync(
        EngineContext context,
        FfmpegOptions engine,
        string inputPath,
        MediaInfo info,
        ExtractAudioOptions options,
        CancellationToken cancellationToken)
    {
        var absoluteIndex = ResolveAudioStream(info, options.AudioStreamIndex);
        var output = context.Workspace.OutputPath($"result.{options.OutputExtension}");
        var command = FfmpegCommandPlanner.ExtractAudio(engine, inputPath, output, options, absoluteIndex);
        var total = EffectiveDuration(info, options.TrimStart, options.TrimDuration, 1.0);

        if (options.Remote) await RunRemoteAsync(context, inputPath, output, total, [command], null, cancellationToken);
        else await RunAsync(context, command, total, JobStage.Encoding, cancellationToken);
        return new EngineResult([output], DescribeResult(info, output, options.Summary()));
    }

    private async Task<EngineResult> ConvertAudioAsync(
        EngineContext context,
        FfmpegOptions engine,
        string inputPath,
        MediaInfo info,
        AudioConvertOptions options,
        CancellationToken cancellationToken)
    {
        if (!info.HasAudio)
        {
            throw new ConversionException("audio_stream_not_found", "O arquivo não contém uma faixa de áudio.");
        }

        var output = context.Workspace.OutputPath($"result.{options.OutputExtension}");
        var command = FfmpegCommandPlanner.ConvertAudio(engine, inputPath, output, options);
        var total = EffectiveDuration(info, options.TrimStart, options.TrimDuration, 1.0);

        if (options.Remote) await RunRemoteAsync(context, inputPath, output, total, [command], null, cancellationToken);
        else await RunAsync(context, command, total, JobStage.Encoding, cancellationToken);
        return new EngineResult([output], DescribeResult(info, output, options.Summary()));
    }

    /// <summary>Mede, calcula um ganho só para a música inteira e grava. Quando os picos são segurados, confere o volume de novo.</summary>
    private async Task<EngineResult> NormalizeAsync(EngineContext context, FfmpegOptions engine, string inputPath, MediaInfo info, AudioNormalizeOptions options, CancellationToken token)
    {
        if (!info.HasAudio) throw new ConversionException("audio_stream_not_found", "O arquivo não contém uma faixa de áudio.");
        var extension = LoudnessPlan.Extension(options, inputPath);
        var output = context.Workspace.OutputPath($"result.{extension}");
        var rate = info.AudioStreams[0].SampleRateHz ?? 44_100;
        const string Marker = "{filtro}";
        if (options.Remote)
        {
            var volume = new JsonObject { ["alvo"] = options.TargetLufs, ["teto"] = AudioNormalizeOptions.Ceiling, ["taxa"] = rate };
            await RunRemoteAsync(context, inputPath, output, info.Duration, [FfmpegCommandPlanner.NormalizeAudio(engine, inputPath, output, Marker, extension, info)],
                (volume, FfmpegCommandPlanner.MeasureLoudness(engine, inputPath, Marker)), token);
            return new EngineResult([output], DescribeResult(info, output, $"{options.Summary()} · {remote!.Name}"));
        }

        async Task<(double Loudness, double Peak)?> MeasureAsync(string filter, double from, double to) => LoudnessPlan.Read(
            await RunAsync(context, FfmpegCommandPlanner.MeasureLoudness(engine, inputPath, filter), info.Duration, JobStage.Probing, token, from, to, "Medindo o volume"));

        var (plan, note) = ("anull", "sem som");
        if (await MeasureAsync("anull", 0, 0.25) is var (loudness, peak))
        {
            var gain = LoudnessPlan.Gain(loudness, options.TargetLufs);
            plan = LoudnessPlan.Filter(gain, peak, rate);
            var final = loudness + gain;
            // O limitador tira um pouco do volume: confere e completa. Uma correção pequena dispensa nova medida.
            for (var measure = 1; LoudnessPlan.NeedsLimiter(gain, peak) && await MeasureAsync(plan, 0.17 + measure * 0.08, 0.25 + measure * 0.08) is var (after, _); measure++)
            {
                final = after;
                var missing = LoudnessPlan.Complete(gain, loudness, peak, after, options.TargetLufs) - gain;
                if (measure == LoudnessPlan.LimiterMeasures || Math.Abs(missing) < 0.05) break;
                gain += missing;
                if (gain < LoudnessPlan.MaximumGain) final = options.TargetLufs;
                plan = LoudnessPlan.Filter(gain, peak, rate);
                if (Math.Abs(missing) <= 1) break;
            }
            note = $"{loudness:0.0} → {final:0.0} LUFS";
        }
        await RunAsync(context, FfmpegCommandPlanner.NormalizeAudio(engine, inputPath, output, plan, extension, info), info.Duration, JobStage.Encoding, token, 0.5, 1, "Gravando a música");
        return new EngineResult([output], DescribeResult(info, output, note));
    }

    /// <summary>
    /// A mesma conversão na VPS ou no Colab do cliente: vai o arquivo, e volta o resultado. Os
    /// caminhos deste computador nunca saem daqui: no lugar deles vão marcadores.
    /// </summary>
    private async Task RunRemoteAsync(EngineContext context, string inputPath, string outputPath, TimeSpan? duration, IReadOnlyList<CommandSpec> attempts,
        (JsonObject Settings, CommandSpec Measure)? volume, CancellationToken token)
    {
        if (remote is null) throw new ConversionException("operation_not_available", "O motor remoto só existe no aplicativo do Windows.");
        JsonArray Arguments(CommandSpec c) => new([.. c.Arguments.Select(a => (JsonNode)(a == inputPath ? "{entrada}" : a == outputPath ? "{saida}" : a))]);
        var settings = new JsonObject
        {
            ["entrada"] = "arquivo", ["extensaoEntrada"] = Path.GetExtension(inputPath).TrimStart('.').ToLowerInvariant(), ["extensao"] = Path.GetExtension(outputPath).TrimStart('.'),
            ["duracao"] = duration?.TotalSeconds ?? 0, ["comandos"] = new JsonArray([.. attempts.Select(a => (JsonNode)Arguments(a))]),
        };
        if (volume is var (values, measure)) (settings["volume"], settings["medir"]) = (values, Arguments(measure));
        var started = System.Diagnostics.Stopwatch.StartNew();
        var progress = new RemoteProgress(p => context.Progress.Report(new JobProgress { Percent = p.Fraction, Stage = JobStage.Encoding, Message = p.Stage }));
        var result = await remote.RunAsync([new RemoteTrack("arquivo", inputPath, 1, Raw: true)], [new RemoteStage("midia", null, settings)], ["convertido"], context.Workspace.WorkDirectory, progress, token);
        File.Move(result[0].Path, outputPath, overwrite: true);
        log.Write(LogChannel.Ffmpeg, $"{context.Job.Id:N} · convertido em {remote.Name} em {started.Elapsed.TotalSeconds:0} s");
    }

    private sealed class RemoteProgress(Action<(string Stage, double Fraction)> report) : IProgress<(string Stage, double Fraction)>
    {
        public void Report((string Stage, double Fraction) value) => report(value);
    }

    private async Task<EngineResult> ToGifAsync(
        EngineContext context,
        FfmpegOptions engine,
        string inputPath,
        MediaInfo info,
        VideoToGifOptions options,
        CancellationToken cancellationToken)
    {
        if (!info.HasVideo)
        {
            throw new ConversionException("video_stream_not_found", "O arquivo não contém uma faixa de vídeo.");
        }

        var output = context.Workspace.OutputPath("result.gif");
        var command = FfmpegCommandPlanner.ToGif(engine, inputPath, output, options);
        var total = EffectiveDuration(info, options.TrimStart, options.TrimDuration, 1.0);

        await RunAsync(context, command, total, JobStage.Encoding, cancellationToken);
        return new EngineResult([output], DescribeResult(info, output, options.Summary()));
    }

    private async Task<EngineResult> ToFramesAsync(
        EngineContext context,
        FfmpegOptions engine,
        string inputPath,
        MediaInfo info,
        VideoToFramesOptions options,
        CancellationToken cancellationToken)
    {
        if (!info.HasVideo)
        {
            throw new ConversionException("video_stream_not_found", "O arquivo não contém uma faixa de vídeo.");
        }

        var pattern = context.Workspace.OutputPath($"frame_%05d.{options.OutputExtension}");
        var command = FfmpegCommandPlanner.ToFrames(engine, inputPath, pattern, options);
        var total = EffectiveDuration(info, options.TrimStart, options.TrimDuration, 1.0);

        await RunAsync(context, command, total, JobStage.Encoding, cancellationToken);

        var frames = Directory
            .EnumerateFiles(context.Workspace.OutputDirectory, $"frame_*.{options.OutputExtension}")
            .Order(StringComparer.Ordinal)
            .ToArray();

        if (frames.Length == 0)
        {
            throw new ConversionException("empty_output", "Nenhum quadro foi extraído do vídeo.");
        }

        return new EngineResult(frames, $"{frames.Length} quadro(s) extraído(s)");
    }

    private static int ResolveAudioStream(MediaInfo info, int requestedIndex)
    {
        if (info.AudioStreams.Count == 0)
        {
            throw new ConversionException("audio_stream_not_found", "Este arquivo não possui faixa de áudio.");
        }

        if (requestedIndex >= info.AudioStreams.Count)
        {
            throw new ConversionException(
                "audio_stream_not_found",
                $"O arquivo tem {info.AudioStreams.Count} faixa(s) de áudio; a faixa {requestedIndex + 1} não existe.");
        }

        return info.AudioStreams[requestedIndex].Index;
    }

    private static TimeSpan? EffectiveDuration(MediaInfo info, TimeSpan? trimStart, TimeSpan? trimDuration, double speed)
    {
        var total = info.Duration;
        if (total is null)
        {
            return null;
        }

        var remaining = total.Value - (trimStart ?? TimeSpan.Zero);
        if (trimDuration is not null && trimDuration.Value < remaining)
        {
            remaining = trimDuration.Value;
        }

        if (remaining <= TimeSpan.Zero)
        {
            return null;
        }

        // A barra segue o tempo de saida: acelerar o video encurta o total processado.
        return speed > 0 ? remaining / speed : remaining;
    }

    /// <summary>Roda o FFmpeg na fatia [from, to] da barra e devolve a saída de erro dele.</summary>
    private async Task<string> RunAsync(
        EngineContext context,
        CommandSpec command,
        TimeSpan? totalDuration,
        JobStage stage,
        CancellationToken cancellationToken,
        double from = 0,
        double to = 1,
        string? message = null)
    {
        context.Progress.Report(JobProgress.Step(stage, message));
        log.Write(
            LogChannel.Ffmpeg,
            $"{context.Job.Id:N} · {SafeDiagnostics.FromEngine(command.Describe(), context.Workspace.JobDirectory, context.Job.InputPath ?? string.Empty)}");

        var reader = new FfmpegProgressReader(
            totalDuration,
            (percent, speed) => context.Progress.Report(new JobProgress
            {
                Percent = from + (to - from) * percent,
                Stage = stage,
                Message = message,
                SpeedFactor = speed
            }));

        var result = await processRunner.RunAsync(
            command,
            workingDirectory: context.Workspace.WorkDirectory,
            temporaryDirectory: context.Workspace.TempDirectory,
            onStandardOutputLine: reader.OnLine,
            cancellationToken: cancellationToken);

        if (result.ExitCode == 0)
        {
            return result.StandardError;
        }

        var detail = SafeDiagnostics.FromEngine(
            result.StandardError,
            context.Workspace.JobDirectory,
            context.Job.InputPath ?? string.Empty);
        log.Error("ffmpeg_failed", $"{context.Job.Id:N} · saída {result.ExitCode} · {detail}");
        throw new ConversionException(
            "ffmpeg_failed",
            $"O FFmpeg terminou com erro ({result.ExitCode}). Detalhe: {detail}");
    }

    private static string DescribeResult(MediaInfo info, string outputPath, string summary)
    {
        var outputSize = new FileInfo(outputPath).Length;
        return info.SizeBytes > 0
            ? $"{summary} · {MediaInfo.FormatBytes(info.SizeBytes)} → {MediaInfo.FormatBytes(outputSize)}"
            : summary;
    }
}
