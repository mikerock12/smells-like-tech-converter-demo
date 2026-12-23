using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Abstractions;
using SmellsLikeTech.Converter.Core.Jobs;
using SmellsLikeTech.Converter.Core.Media;
using SmellsLikeTech.Converter.Core.Operations;
using SmellsLikeTech.Converter.Core.Options;
using SmellsLikeTech.Converter.Core.Remote;
using SmellsLikeTech.Converter.Engine.FFmpeg;
using SmellsLikeTech.Converter.Infrastructure.Execution;

namespace SmellsLikeTech.Converter.Engine.Speech;

/// <summary>
/// Speech-to-Text neste computador ou, com <see cref="TranscribeOptions.Remote"/>, na máquina do cliente. O FFmpeg extrai e normaliza o áudio em PCM mono 16 kHz e
/// o whisper.cpp embutido no FFmpeg produz TXT, SRT ou VTT.
/// </summary>
public sealed class WhisperTranscriptionEngine(
    Func<FfmpegOptions> optionsAccessor,
    ProcessRunner processRunner,
    FfprobeInspector inspector,
    WhisperModelCatalog catalog,
    Func<int> maximumMinutesAccessor,
    IConverterLog log,
    IRemoteMotor? remote = null) : IConversionEngine
{
    public string Name => "whisper.cpp";

    public bool CanExecute(string operation) => operation == OperationIds.SpeechTranscribe;

    public async Task<EngineResult> ExecuteAsync(EngineContext context, CancellationToken cancellationToken)
    {
        if (context.Job.Options is not TranscribeOptions options)
        {
            throw new ConversionException("operation_not_available", "Opções inválidas para transcrição.");
        }

        options.Validate();

        var inputPath = context.Job.InputPath
            ?? throw new ConversionException("missing_input", "A transcrição precisa de um arquivo de áudio ou vídeo.");

        // O modelo pedido pode nao estar baixado. Cair no melhor instalado e o que o
        // produto promete, mas isso so acontecia na tela do aplicativo, que resolvia antes
        // de montar o job. Quem chega pelo plugin nao passa por aquela tela e recebia uma
        // recusa mesmo tendo outro modelo pronto para usar.
        if (options.Remote && remote is null)
        {
            throw new ConversionException("remote_missing", "Conecte uma VPS ou o Colab em Configurações → Motor remoto.");
        }

        // Na máquina do cliente vale o modelo pedido: ela baixa o dela e nada ocupa este disco.
        var escolhido = options.Remote ? options.Model : catalog.ResolvePreferred(options.Model);
        var model = catalog.Find(escolhido)
            ?? throw new ConversionException("unsupported_model", "Modelo Whisper desconhecido.");

        if (!options.Remote && !model.IsInstalled)
        {
            throw new ConversionException(
                "model_not_installed",
                "Nenhum modelo de transcrição está instalado. Baixe um em Configurações → Modelos.");
        }

        context.Progress.Report(JobProgress.Step(JobStage.Probing));
        var info = context.Job.Input ?? await inspector.InspectAsync(inputPath, cancellationToken);

        if (info.AudioStreams.Count == 0)
        {
            throw new ConversionException("audio_stream_not_found", "Este arquivo não possui faixa de áudio para transcrever.");
        }

        var maximumMinutes = Math.Clamp(maximumMinutesAccessor(), 1, 1440);
        if (info.Duration is { } duration && duration > TimeSpan.FromMinutes(maximumMinutes))
        {
            throw new ConversionException(
                "media_too_long",
                $"A mídia tem {MediaInfo.FormatDuration(duration)} e o limite atual é de {maximumMinutes} minutos.");
        }

        var engine = optionsAccessor();
        var streamIndex = info.AudioStreams[
            Math.Min(options.AudioStreamIndex, info.AudioStreams.Count - 1)].Index;

        // 1) Áudio previsível para o motor: PCM mono 16 kHz.
        var preparedWave = context.Workspace.WorkPath("speech-input.wav");
        context.Progress.Report(JobProgress.Step(JobStage.PreprocessingAudio));
        await RunAsync(
            context,
            FfmpegCommandPlanner.PrepareSpeechAudio(engine, inputPath, preparedWave, streamIndex),
            info.Duration,
            JobStage.PreprocessingAudio,
            0,
            options.Remote ? 0.05 : 0.2,
            cancellationToken);

        if (!File.Exists(preparedWave) || new FileInfo(preparedWave).Length < 1024)
        {
            throw new ConversionException("invalid_audio", "Não foi possível preparar o áudio para transcrição.");
        }

        // 2) Transcrição. O motor sempre produz SRT: TXT e VTT saem dele já validado,
        //    garantindo timestamps conferidos mesmo quando a saída final é texto puro.
        const string EngineFormat = "srt";
        var intermediateSrt = context.Workspace.WorkPath("transcript.srt");

        context.Progress.Report(JobProgress.Step(JobStage.Transcribing));
        if (options.Remote)
        {
            await TranscribeRemotelyAsync(context, engine, preparedWave, intermediateSrt, options, cancellationToken);
        }
        else
        {
            await RunAsync(
                context,
                FfmpegCommandPlanner.Transcribe(engine, preparedWave, intermediateSrt, model.Path, options, EngineFormat),
                info.Duration,
                JobStage.Transcribing,
                0.2,
                0.97,
                cancellationToken);
        }

        if (!File.Exists(intermediateSrt))
        {
            throw new ConversionException("transcription_failed", "O motor não produziu nenhuma legenda.");
        }

        // O motor numera a partir de zero, estende o último trecho além do fim da mídia
        // e às vezes inventa marcadores de ruído no silêncio. Isso é acertado aqui, antes
        // de qualquer saída ser gerada.
        var blocks = await SubtitleConverter.NormalizeSrtAsync(intermediateSrt, info.Duration, cancellationToken);
        if (blocks == 0)
        {
            throw new ConversionException(
                "no_speech_detected",
                "Nenhuma fala foi reconhecida neste áudio.");
        }

        await SubtitleConverter.ValidateSrtAsync(intermediateSrt, info.Duration, cancellationToken);

        context.Progress.Report(JobProgress.Step(JobStage.WritingOutput));
        var output = context.Workspace.OutputPath($"result.{options.OutputExtension}");

        switch (options.OutputFormat)
        {
            case "srt":
                File.Move(intermediateSrt, output, overwrite: true);
                break;
            case "vtt":
                await SubtitleConverter.ConvertSrtToVttAsync(intermediateSrt, output, cancellationToken);
                break;
            default:
                await SubtitleConverter.WriteTextFromSrtAsync(intermediateSrt, output, cancellationToken);
                break;
        }

        // O conteúdo transcrito nunca entra no log: apenas a contagem de blocos.
        log.Write(LogChannel.Speech, $"{context.Job.Id:N} · transcrição concluída · {blocks} bloco(s) · modelo {options.Model}{(options.Remote ? $" · {remote!.Name}" : "")}");
        return new EngineResult([output], $"{blocks} trecho(s) · modelo {model.DisplayName}{(options.Remote ? $" · {remote!.Name}" : "")}");
    }

    /// <summary>O áudio preparado vai em FLAC mono (metade do tamanho) e a máquina do cliente devolve o SRT.</summary>
    private async Task TranscribeRemotelyAsync(EngineContext context, FfmpegOptions engine, string wave, string destination,
        TranscribeOptions options, CancellationToken token)
    {
        var audio = context.Workspace.WorkPath("speech-input.flac");
        await RunAsync(context, FfmpegCommandPlanner.CompressSpeechAudio(engine, wave, audio), null, JobStage.PreprocessingAudio, 0.05, 0.05, token);
        var stage = new RemoteStage("fala", null, new System.Text.Json.Nodes.JsonObject
        {
            ["entrada"] = "audio", ["nome"] = options.Model, ["idioma"] = options.Language,
        });
        var result = await remote!.RunAsync([new RemoteTrack("audio", audio, 1, Raw: true)], [stage], ["legenda"], context.Workspace.WorkDirectory,
            new Relay(p => context.Progress.Report(new JobProgress { Percent = 0.05 + (0.92 * p.Fraction), Stage = JobStage.Transcribing, Message = p.Stage })), token);
        File.Move(result.Single(t => t.Name == "legenda").Path, destination, overwrite: true);
    }

    private sealed class Relay(Action<(string Stage, double Fraction)> send) : IProgress<(string Stage, double Fraction)>
    {
        public void Report((string Stage, double Fraction) value) => send(value);
    }

    private async Task RunAsync(
        EngineContext context,
        CommandSpec command,
        TimeSpan? totalDuration,
        JobStage stage,
        double progressFloor,
        double progressCeiling,
        CancellationToken cancellationToken)
    {
        var reader = new FfmpegProgressReader(
            totalDuration,
            (percent, speed) => context.Progress.Report(new JobProgress
            {
                Percent = percent is null ? null : progressFloor + ((progressCeiling - progressFloor) * percent.Value),
                Stage = stage,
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
            return;
        }

        var detail = SafeDiagnostics.FromEngine(
            result.StandardError,
            context.Workspace.JobDirectory,
            context.Job.InputPath ?? string.Empty);
        log.Error("transcription_failed", $"{context.Job.Id:N} · saída {result.ExitCode} · {detail}");
        throw new ConversionException("transcription_failed", $"Falha na transcrição ({result.ExitCode}). Detalhe: {detail}");
    }
}
