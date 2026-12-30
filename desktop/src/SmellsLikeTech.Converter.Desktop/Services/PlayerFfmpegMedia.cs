using System.Collections.Concurrent;
using System.Diagnostics;
using System.Globalization;
using System.Runtime.InteropServices.WindowsRuntime;
using System.Text.Json;
using NAudio.Wave;
using SmellsLikeTech.Converter.Infrastructure.Execution;
using Windows.Media.Core;
using Windows.Media.MediaProperties;

namespace SmellsLikeTech.Converter.Desktop.Services;

/// <summary>Uma faixa de áudio, com o idioma e o título que o arquivo traz.</summary>
internal sealed record PlayerFfmpegTrack(string? Language, string? Title, int Channels);

/// <summary>O que o ffprobe encontrou num arquivo: a primeira trilha de vídeo e a de áudio escolhida.</summary>
internal sealed record PlayerFfmpegInfo(TimeSpan Duration, int Width, int Height, double FrameRate, bool Interlaced,
    int AudioTracks, int AudioChannels, int AudioRate, string? VideoCodec, string? AudioCodec)
{
    /// <summary>As faixas de áudio, na ordem do arquivo.</summary>
    public IReadOnlyList<PlayerFfmpegTrack> Tracks { get; init; } = [];
    public bool HasVideo => Width > 0 && Height > 0;
    public bool HasAudio => AudioTracks > 0;
}

/// <summary>
/// Núcleo de reserva do SLT Player, na mesma ideia do LAV Splitter e dos LAV Decoders do
/// MPC-HC: o FFmpeg (libavformat e libavcodec) lê o contêiner e decodifica qualquer codec que
/// ele conheça, e o Player entrega os quadros NV12 e o PCM ao Windows por um MediaStreamSource.
/// O Windows só apresenta. Entra quando a Media Foundation recusa o arquivo, não responde ou
/// não acha nenhuma trilha. Buscar recomeça o FFmpeg na posição pedida.
/// </summary>
internal sealed partial class PlayerFfmpegMedia : IDisposable
{
    private const int AudioRate = 48000;
    private const int AudioChannels = 2;
    private const int AudioFrames = 2048;
    private readonly string ffmpeg;
    private readonly string path;
    private readonly int audioTrack;
    private readonly int frameBytes;
    private readonly int width;
    private readonly int height;
    private readonly double frameRate;
    private readonly object gate = new();
    private readonly ConcurrentBag<byte[]> framePool = [];
    private readonly ConcurrentBag<byte[]> audioPool = [];
    private Process? video;
    private Process? audio;
    private long videoFrames;
    private long audioSamples;
    private TimeSpan origin;
    private bool started;
    private bool disposed;
    private Exception? failure;

    private PlayerFfmpegMedia(string ffmpeg, string path, PlayerFfmpegInfo info, int audioTrack)
    {
        this.ffmpeg = ffmpeg;
        this.path = path;
        this.audioTrack = audioTrack;
        Info = info;
        IMediaStreamDescriptor? videoDescriptor = null;
        IMediaStreamDescriptor? audioDescriptor = null;
        if (info.HasVideo)
        {
            (width, height) = OutputSize(info.Width, info.Height);
            frameRate = info.FrameRate is > 1 and <= 120 ? info.FrameRate : 30;
            frameBytes = width * height * 3 / 2;
            var properties = VideoEncodingProperties.CreateUncompressed(MediaEncodingSubtypes.Nv12, (uint)width, (uint)height);
            var (numerator, denominator) = Fraction(frameRate);
            properties.FrameRate.Numerator = numerator;
            properties.FrameRate.Denominator = denominator;
            videoDescriptor = new VideoStreamDescriptor(properties);
        }
        if (info.HasAudio)
        {
            var properties = AudioEncodingProperties.CreatePcm(AudioRate, AudioChannels, 32);
            properties.Subtype = MediaEncodingSubtypes.Float;
            audioDescriptor = new AudioStreamDescriptor(properties);
        }
        Source = videoDescriptor is not null && audioDescriptor is not null ? new MediaStreamSource(videoDescriptor, audioDescriptor)
            : new MediaStreamSource(videoDescriptor ?? audioDescriptor ?? throw new InvalidDataException("Sem trilhas de áudio ou vídeo."));
        Source.CanSeek = info.Duration > TimeSpan.Zero;
        if (info.Duration > TimeSpan.Zero) Source.Duration = info.Duration;
        Source.BufferTime = TimeSpan.FromMilliseconds(250);
        Source.Starting += OnStarting;
        Source.SampleRequested += OnSampleRequested;
        Source.Closed += (_, _) => Dispose();
    }

    public MediaStreamSource Source { get; }
    public PlayerFfmpegInfo Info { get; }
    public int AudioTrack => audioTrack;
    public Exception? Failure => Volatile.Read(ref failure);

    /// <summary>O FFmpeg e o ffprobe que o Converter usa, ou nulo quando não estão instalados.</summary>
    public static (string Ffmpeg, string Ffprobe)? Tools()
    {
        try
        {
            var (ffmpegPath, ffprobePath) = ConfiguredPaths();
            var ffmpeg = ExecutableGuard.Locate(ffmpegPath);
            var ffprobe = ExecutableGuard.Locate(ffprobePath);
            return ffmpeg is not null && ffprobe is not null ? (ffmpeg, ffprobe) : null;
        }
        catch (Exception error) when (error is not OutOfMemoryException) { return null; }
    }

    public static async Task<PlayerFfmpegMedia?> OpenAsync(string path, int audioTrack, CancellationToken cancellation)
    {
        if (Tools() is not { } tools) return null;
        var info = await ProbeAsync(tools.Ffprobe, path, audioTrack, cancellation);
        if (info is null || !info.HasVideo && !info.HasAudio) return null;
        return new PlayerFfmpegMedia(tools.Ffmpeg, path, info, Math.Clamp(audioTrack, 0, Math.Max(0, info.AudioTracks - 1)));
    }

    // A Media Foundation pode abrir um MP4 PQ com som, duração e até uma trilha de
    // vídeo, mas sem entregar imagem. Nesse caso MediaFailed nunca chama a reserva.
    internal static async Task<PlayerFfmpegMedia?> OpenHdrAsync(string path, CancellationToken cancellation)
    {
        if (path.Length == 0 || Tools() is not { } tools) return null;
        var color = await Task.Run(() => PlayerVideoColor.Read(path, 0), cancellation);
        if (color is not { Primaries: 9, Transfer: 16 }) return null;
        var info = await ProbeAsync(tools.Ffprobe, path, 0, cancellation);
        return info is { HasVideo: true, VideoCodec: "hevc" }
            ? new PlayerFfmpegMedia(tools.Ffmpeg, path, info, 0)
            : null;
    }

    public static async Task<PlayerFfmpegInfo?> ProbeAsync(string path, CancellationToken cancellation) =>
        Tools() is { } tools ? await ProbeAsync(tools.Ffprobe, path, 0, cancellation) : null;

    private static async Task<PlayerFfmpegInfo?> ProbeAsync(string ffprobe, string path, int audioTrack, CancellationToken cancellation)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        timeout.CancelAfter(TimeSpan.FromSeconds(20));
        var start = new ProcessStartInfo(ffprobe)
        {
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            UseShellExecute = false,
            CreateNoWindow = true,
            StandardOutputEncoding = System.Text.Encoding.UTF8,
        };
        foreach (var argument in new[] { "-v", "error", "-show_format", "-show_streams", "-of", "json", "--", path })
            start.ArgumentList.Add(argument);
        using var process = Process.Start(start) ?? throw new InvalidOperationException("ffprobe");
        _ = process.StandardError.ReadToEndAsync(timeout.Token);
        try
        {
            var text = await process.StandardOutput.ReadToEndAsync(timeout.Token);
            await process.WaitForExitAsync(timeout.Token);
            return process.ExitCode == 0 ? Parse(text, audioTrack) : null;
        }
        catch (OperationCanceledException)
        {
            try { process.Kill(true); } catch (InvalidOperationException) { }
            if (cancellation.IsCancellationRequested) throw;
            return null;
        }
    }

    internal static PlayerFfmpegInfo? Parse(string json, int audioTrack = 0)
    {
        try
        {
            using var document = JsonDocument.Parse(json);
            var root = document.RootElement;
            double Number(JsonElement element, string name) =>
                element.TryGetProperty(name, out var value) && double.TryParse(value.ValueKind == JsonValueKind.Number ? value.GetRawText() : value.GetString(),
                    NumberStyles.Float, CultureInfo.InvariantCulture, out var number) && double.IsFinite(number) ? number : 0;
            var seconds = root.TryGetProperty("format", out var format) ? Number(format, "duration") : 0;
            int width = 0, height = 0, channels = 0, rate = 0, audios = 0;
            double fps = 0;
            var interlaced = false;
            string? videoCodec = null, audioCodec = null;
            var tracks = new List<PlayerFfmpegTrack>();
            if (root.TryGetProperty("streams", out var streams))
            {
                foreach (var stream in streams.EnumerateArray())
                {
                    var type = stream.TryGetProperty("codec_type", out var kind) ? kind.GetString() : null;
                    var codec = stream.TryGetProperty("codec_name", out var name) ? name.GetString() : null;
                    var picture = stream.TryGetProperty("disposition", out var disposition) && disposition.TryGetProperty("attached_pic", out var attached)
                        && attached.ValueKind == JsonValueKind.Number && attached.GetInt32() == 1;
                    if (type == "video" && !picture && width == 0)
                    {
                        width = (int)Number(stream, "width");
                        height = (int)Number(stream, "height");
                        fps = Rate(stream, "avg_frame_rate") is var average and > 0 ? average : Rate(stream, "r_frame_rate");
                        interlaced = stream.TryGetProperty("field_order", out var field) && field.GetString() is "tt" or "bb" or "tb" or "bt";
                        var aspect = stream.TryGetProperty("sample_aspect_ratio", out var sar) ? Ratio(sar.GetString()) : 1;
                        if (aspect is > 0.25 and < 4 && Math.Abs(aspect - 1) > 0.01) width = (int)Math.Round(width * aspect);
                        if (Rotation(stream) is 90 or 270) (width, height) = (height, width);
                        videoCodec = codec;
                        if (seconds <= 0) seconds = Number(stream, "duration");
                    }
                    else if (type == "audio")
                    {
                        if (audios == audioTrack || audioCodec is null)
                        {
                            channels = (int)Number(stream, "channels");
                            rate = (int)Number(stream, "sample_rate");
                            audioCodec = codec;
                            if (seconds <= 0) seconds = Number(stream, "duration");
                        }
                        string? Tag(string key) => stream.TryGetProperty("tags", out var tags) && tags.TryGetProperty(key, out var text) ? text.GetString() : null;
                        tracks.Add(new(Tag("language"), Tag("title"), (int)Number(stream, "channels")));
                        audios++;
                    }
                }
            }
            return new PlayerFfmpegInfo(seconds > 0 ? TimeSpan.FromSeconds(seconds) : TimeSpan.Zero, width, height, fps, interlaced,
                audios, channels, rate, videoCodec, audioCodec) { Tracks = tracks };
        }
        catch (JsonException) { return null; }
    }

    private static double Rate(JsonElement stream, string name) =>
        stream.TryGetProperty(name, out var value) ? Ratio(value.GetString(), '/') : 0;

    private static double Ratio(string? text, char separator = ':')
    {
        var parts = text?.Split(separator);
        return parts is { Length: 2 } && double.TryParse(parts[0], NumberStyles.Float, CultureInfo.InvariantCulture, out var a)
            && double.TryParse(parts[1], NumberStyles.Float, CultureInfo.InvariantCulture, out var b) && b > 0 && a > 0 ? a / b : 0;
    }

    private static int Rotation(JsonElement stream)
    {
        double angle = 0;
        if (stream.TryGetProperty("tags", out var tags) && tags.TryGetProperty("rotate", out var rotate))
            double.TryParse(rotate.GetString(), NumberStyles.Float, CultureInfo.InvariantCulture, out angle);
        if (stream.TryGetProperty("side_data_list", out var sides))
            foreach (var side in sides.EnumerateArray())
                if (side.TryGetProperty("rotation", out var value) && value.ValueKind == JsonValueKind.Number) angle = value.GetDouble();
        return (int)(((Math.Round(angle / 90) * 90) % 360 + 360) % 360);
    }

    /// <summary>Tamanho de saída par, sem passar de 3840 × 2160 (o pipe carrega quadros sem compressão).</summary>
    internal static (int Width, int Height) OutputSize(int width, int height)
    {
        var scale = Math.Min(1.0, Math.Min(3840.0 / Math.Max(width, height), 2160.0 / Math.Min(width, height)));
        static int Even(double value) => Math.Max(2, (int)Math.Round(value / 2) * 2);
        return (Even(width * scale), Even(height * scale));
    }

    private static (uint, uint) Fraction(double rate)
    {
        foreach (var (n, d) in new (uint, uint)[] { (24000, 1001), (30000, 1001), (60000, 1001) })
            if (Math.Abs(rate - n / (double)d) < 0.01) return (n, d);
        return ((uint)Math.Round(rate * 1000), 1000);
    }

    private Process Start(IEnumerable<string> output, TimeSpan position)
    {
        var start = new ProcessStartInfo(ffmpeg)
        {
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            UseShellExecute = false,
            CreateNoWindow = true,
        };
        var arguments = new List<string> { "-hide_banner", "-nostdin", "-v", "error" };
        if (position > TimeSpan.Zero) arguments.AddRange(["-ss", position.TotalSeconds.ToString("0.###", CultureInfo.InvariantCulture)]);
        arguments.AddRange(["-i", path]);
        arguments.AddRange(output);
        arguments.Add("pipe:1");
        foreach (var argument in arguments) start.ArgumentList.Add(argument);
        var process = Process.Start(start) ?? throw new InvalidOperationException("ffmpeg");
        process.ErrorDataReceived += (_, _) => { };
        process.BeginErrorReadLine();
        return process;
    }

    private void Restart(TimeSpan position)
    {
        Stop();
        origin = position;
        videoFrames = 0;
        audioSamples = 0;
        if (Info.HasVideo)
        {
            var filters = (Info.Interlaced ? "bwdif=deint=interlaced," : "") + $"scale={width}:{height}:flags=bicubic,format=nv12";
            video = Start(["-map", "0:V:0", "-an", "-sn", "-dn", "-vf", filters,
                "-fps_mode", "cfr", "-r", frameRate.ToString("0.######", CultureInfo.InvariantCulture), "-f", "rawvideo"], position);
        }
        if (Info.HasAudio)
            audio = Start(["-map", $"0:a:{audioTrack}", "-vn", "-sn", "-dn", "-ac", AudioChannels.ToString(CultureInfo.InvariantCulture),
                "-ar", AudioRate.ToString(CultureInfo.InvariantCulture), "-f", "f32le"], position);
    }

    private void Stop()
    {
        foreach (var process in new[] { video, audio })
        {
            if (process is null) continue;
            try { if (!process.HasExited) process.Kill(true); } catch (Exception error) when (error is InvalidOperationException or System.ComponentModel.Win32Exception) { }
            process.Dispose();
        }
        video = audio = null;
    }

    private void OnStarting(MediaStreamSource sender, MediaStreamSourceStartingEventArgs args)
    {
        lock (gate)
        {
            if (disposed) return;
            try
            {
                var requested = args.Request.StartPosition;
                if (started && requested is null) return;
                var position = requested is { } value ? TimeSpan.FromTicks(Math.Clamp(value.Ticks, 0, Math.Max(0, Info.Duration.Ticks))) : TimeSpan.Zero;
                Restart(position);
                started = true;
                args.Request.SetActualStartPosition(position);
            }
            catch (Exception error) when (error is not OutOfMemoryException) { Fail(sender, error); }
        }
    }

    private void OnSampleRequested(MediaStreamSource sender, MediaStreamSourceSampleRequestedEventArgs args)
    {
        // Cada trilha tem o seu processo e o seu pipe: as duas leituras podem correr juntas.
        Process? process;
        lock (gate)
        {
            if (disposed) return;
            if (!started) Restart(TimeSpan.Zero);
            started = true;
            process = args.Request.StreamDescriptor is AudioStreamDescriptor ? audio : video;
        }
        try
        {
            args.Request.Sample = process is null ? null
                : args.Request.StreamDescriptor is AudioStreamDescriptor ? ReadAudio(process) : ReadVideo(process);
        }
        catch (Exception error) when (error is IOException or ObjectDisposedException or InvalidOperationException)
        {
            // Uma busca encerrou este processo no meio da leitura: o Windows pede de novo.
            lock (gate) { if (!disposed && ReferenceEquals(process, args.Request.StreamDescriptor is AudioStreamDescriptor ? audio : video)) Fail(sender, error); }
        }
    }

    private MediaStreamSample? ReadVideo(Process process)
    {
        if (!framePool.TryTake(out var frame) || frame.Length != frameBytes) frame = new byte[frameBytes];
        if (!Fill(process.StandardOutput.BaseStream, frame, frameBytes)) return null;
        var index = videoFrames++;
        var time = origin + TimeSpan.FromSeconds(index / frameRate);
        var sample = MediaStreamSample.CreateFromBuffer(frame.AsBuffer(0, frameBytes), time);
        sample.Duration = TimeSpan.FromSeconds(1 / frameRate);
        sample.KeyFrame = true;
        sample.Processed += (_, _) => { if (framePool.Count < 6) framePool.Add(frame); };
        return sample;
    }

    private MediaStreamSample? ReadAudio(Process process)
    {
        const int bytes = AudioFrames * AudioChannels * 4;
        if (!audioPool.TryTake(out var block)) block = new byte[bytes];
        var stream = process.StandardOutput.BaseStream;
        var read = 0;
        while (read < bytes)
        {
            var count = stream.Read(block, read, bytes - read);
            if (count == 0) break;
            read += count;
        }
        read -= read % (AudioChannels * 4);
        if (read == 0) return null;
        var time = origin + TimeSpan.FromTicks(audioSamples * TimeSpan.TicksPerSecond / AudioRate);
        audioSamples += read / (AudioChannels * 4);
        var sample = MediaStreamSample.CreateFromBuffer(block.AsBuffer(0, read), time);
        sample.Duration = origin + TimeSpan.FromTicks(audioSamples * TimeSpan.TicksPerSecond / AudioRate) - time;
        sample.Processed += (_, _) => { if (audioPool.Count < 32) audioPool.Add(block); };
        return sample;
    }

    private static bool Fill(Stream stream, byte[] buffer, int length)
    {
        var read = 0;
        while (read < length)
        {
            var count = stream.Read(buffer, read, length - read);
            if (count == 0) return false;
            read += count;
        }
        return true;
    }

    private void Fail(MediaStreamSource sender, Exception error)
    {
        Volatile.Write(ref failure, error);
        try { sender.NotifyError(MediaStreamSourceErrorStatus.Other); } catch (Exception) { }
    }

    public void Dispose()
    {
        lock (gate)
        {
            if (disposed) return;
            disposed = true;
            Stop();
        }
    }
}

/// <summary>
/// O áudio de qualquer arquivo que o FFmpeg leia, em PCM float, para o motor de áudio avançado
/// (velocidade, tom e efeitos). Mudar a posição recomeça o FFmpeg ali.
/// </summary>
internal sealed class PlayerFfmpegAudioStream : WaveStream
{
    private readonly string ffmpeg;
    private readonly string path;
    private readonly int track;
    private readonly long length;
    private Process? process;
    private long position;

    public PlayerFfmpegAudioStream(string path, int track, PlayerFfmpegInfo info, string ffmpeg)
    {
        this.ffmpeg = ffmpeg;
        this.path = path;
        this.track = track;
        var channels = Math.Clamp(info.AudioChannels, 1, 8);
        var rate = Math.Clamp(info.AudioRate is > 0 ? info.AudioRate : 48000, 8000, 192000);
        WaveFormat = WaveFormat.CreateIeeeFloatWaveFormat(rate, channels);
        length = (long)(info.Duration.TotalSeconds * rate) * WaveFormat.BlockAlign;
        Open(0);
    }

    public static PlayerFfmpegAudioStream? TryOpen(string path, int track)
    {
        if (PlayerFfmpegMedia.Tools() is not { } tools) return null;
        var info = PlayerFfmpegMedia.ProbeAsync(path, CancellationToken.None).GetAwaiter().GetResult();
        return info is { HasAudio: true } ? new PlayerFfmpegAudioStream(path, Math.Clamp(track, 0, info.AudioTracks - 1), info, tools.Ffmpeg) : null;
    }

    public override WaveFormat WaveFormat { get; }
    public override long Length => length;

    public override long Position
    {
        get => position;
        set => Open(Math.Clamp(value - value % WaveFormat.BlockAlign, 0, Math.Max(0, length)));
    }

    private void Open(long at)
    {
        StopProcess();
        var start = new ProcessStartInfo(ffmpeg) { RedirectStandardOutput = true, RedirectStandardError = true, UseShellExecute = false, CreateNoWindow = true };
        var seconds = at / (double)WaveFormat.AverageBytesPerSecond;
        var arguments = new List<string> { "-hide_banner", "-nostdin", "-v", "error" };
        if (seconds > 0) arguments.AddRange(["-ss", seconds.ToString("0.######", CultureInfo.InvariantCulture)]);
        arguments.AddRange(["-i", path, "-map", $"0:a:{track}", "-vn", "-sn", "-dn",
            "-ac", WaveFormat.Channels.ToString(CultureInfo.InvariantCulture), "-ar", WaveFormat.SampleRate.ToString(CultureInfo.InvariantCulture),
            "-f", "f32le", "pipe:1"]);
        foreach (var argument in arguments) start.ArgumentList.Add(argument);
        process = Process.Start(start) ?? throw new InvalidOperationException("ffmpeg");
        process.ErrorDataReceived += (_, _) => { };
        process.BeginErrorReadLine();
        position = at;
    }

    public override int Read(byte[] buffer, int offset, int count)
    {
        if (process is null) return 0;
        count -= count % WaveFormat.BlockAlign;
        var stream = process.StandardOutput.BaseStream;
        var read = 0;
        while (read < count)
        {
            var got = stream.Read(buffer, offset + read, count - read);
            if (got == 0) break;
            read += got;
        }
        read -= read % WaveFormat.BlockAlign;
        position += read;
        return read;
    }

    private void StopProcess()
    {
        if (process is null) return;
        try { if (!process.HasExited) process.Kill(true); } catch (Exception error) when (error is InvalidOperationException or System.ComponentModel.Win32Exception) { }
        process.Dispose();
        process = null;
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing) StopProcess();
        base.Dispose(disposing);
    }
}
