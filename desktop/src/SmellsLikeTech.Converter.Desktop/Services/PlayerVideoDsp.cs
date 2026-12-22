using System.Runtime.InteropServices;
using System.Runtime.InteropServices.WindowsRuntime;
using NAudio.MediaFoundation;
using Windows.Media.Core;
using Windows.Media.MediaProperties;

namespace SmellsLikeTech.Converter.Desktop.Services;

/// <summary>Entrega o vídeo comprimido e o PCM do Rust à mesma sessão de apresentação do Windows.</summary>
internal sealed class PlayerVideoDsp : IDisposable
{
    private static readonly Guid VideoSize = new("1652c33d-d6b2-4012-b834-72030849a37d");
    private static readonly Guid VideoRate = new("c459a2e8-3d2c-4e44-b132-fee5156c7bb0");
    private static readonly Guid SequenceHeader = new("3c036de7-3ad0-4c9e-9216-ee6d6ac21cb3");
    private static readonly Guid[] VideoAttributes =
    [
        new("5fb0fce9-be5c-4935-a811-ec838f8eed93"), // Transferência
        new("dbfbe4d7-0740-4ee0-8192-850ab0e21935"), // Primárias
        new("3e23d450-2c75-4d25-a00e-b91670d12327"), // Matriz
        new("c21b8ee5-b956-4071-8daf-325edf5cab11"), // Faixa
        new("e2724bb8-e676-4806-b4b2-a8d6efb44ccd"), // Entrelaçamento
    ];
    private static readonly Guid KeyFrame = new("9cdf01d8-a0f0-43ba-b077-eaa06cbd728a");
    private static readonly Guid DecodeTimestamp = new("73a954d4-09e2-4861-befc-94bd97c08e6e");
    private static readonly Guid H264 = new("34363248-0000-0010-8000-00aa00389b71");
    private static readonly Guid Hevc = new("43564548-0000-0010-8000-00aa00389b71");
    private static readonly Guid Vp8 = new("30385056-0000-0010-8000-00aa00389b71");
    private static readonly Guid Vp9 = new("30395056-0000-0010-8000-00aa00389b71");
    private readonly int videoStream;
    private readonly string path;
    private readonly object gate = new();
    private readonly PlayerTempoSettings settings;
    private readonly IMFSourceReader decoder;
    private readonly byte[] pcmBlock;
    private readonly TimeSpan videoFrameDuration;
    private PlayerPcmSource pcm;
    private long audioStart;
    private long audioFrames;
    private bool started;
    private bool disposed;
    private PlayerSoundSettings sound;
    private int analyze;
    private float peak;
    private float rms;
    private float[]? spectrum;
    private Exception? failure;

    public PlayerVideoDsp(string path, TimeSpan start, PlayerTempoSettings settings, PlayerSoundSettings sound)
    {
        this.path = path;
        this.settings = settings;
        this.sound = sound;
        pcm = new PlayerPcmSource(path, start, settings, sound);
        try
        {
            decoder = PlayerMfMedia.Open(path);
            videoStream = PlayerMfMedia.Select(decoder, MediaTypes.MFMediaType_Video, settings.VideoTrack);
            decoder.GetNativeMediaType(videoStream, 0, out var native);
            try
            {
                var video = GetVideoEncoding(native, PlayerVideoColor.Read(path, settings.VideoTrack));
                if (video.FrameRate.Numerator > 0 && video.FrameRate.Denominator > 0)
                    videoFrameDuration = TimeSpan.FromSeconds(video.FrameRate.Denominator / (double)video.FrameRate.Numerator);
                decoder.SetCurrentMediaType(videoStream, IntPtr.Zero, native);

                // IEEE float conserva a saída do DSP até o mixer do Windows.
                var audio = AudioEncodingProperties.CreatePcm((uint)pcm.Format.SampleRate, (uint)pcm.Format.Channels, 32);
                audio.Subtype = MediaEncodingSubtypes.Float;
                Source = new MediaStreamSource(new VideoStreamDescriptor(video), new AudioStreamDescriptor(audio))
                {
                    CanSeek = true,
                    Duration = ToPlaybackTime(pcm.Duration),
                    BufferTime = TimeSpan.FromMilliseconds(75),
                };
            }
            finally { Marshal.ReleaseComObject(native); }

            Start = pcm.Start;
            Duration = pcm.Duration;
            ProcessRate = pcm.Format.SampleRate;
            SourceChannels = pcm.SourceChannels;
            StereoEffectsAvailable = pcm.Format.Channels == 2;
            pcmBlock = new byte[PlayerPcmSource.Block * pcm.Format.BlockAlign];
            Source.Starting += OnStarting;
            Source.SampleRequested += OnSampleRequested;
        }
        catch
        {
            if (decoder is not null) Marshal.ReleaseComObject(decoder);
            pcm.Dispose();
            throw;
        }
    }

    public MediaStreamSource Source { get; }
    public TimeSpan Start { get; }
    public TimeSpan Duration { get; }
    public int ProcessRate { get; }
    public int SourceChannels { get; }
    public bool StereoEffectsAvailable { get; }
    public PlayerSoundSettings Sound { set => Volatile.Write(ref sound, value); }
    public bool Analyze { set => Volatile.Write(ref analyze, value ? 1 : 0); }
    public float Peak => Volatile.Read(ref peak);
    public float Rms => Volatile.Read(ref rms);
    public float[]? Spectrum => Volatile.Read(ref spectrum);
    public Exception? Failure => Volatile.Read(ref failure);

    public TimeSpan ToPlaybackTime(TimeSpan position) => TimeSpan.FromTicks((long)Math.Round(position.Ticks / settings.Speed));

    public TimeSpan ToSourceTime(TimeSpan position) =>
        TimeSpan.FromTicks(Math.Clamp((long)Math.Round(position.Ticks * settings.Speed), 0, Duration.Ticks));

    internal static VideoEncodingProperties GetVideoEncoding(IMFMediaType native, PlayerVideoColor? container)
    {
        native.GetGUID(MediaFoundationAttributes.MF_MT_SUBTYPE, out var codec);
        var video = codec == H264 ? VideoEncodingProperties.CreateH264()
            : codec == Hevc ? VideoEncodingProperties.CreateHevc()
            : codec == Vp8 ? new VideoEncodingProperties { Subtype = "VP8" }
            : codec == Vp9 ? new VideoEncodingProperties { Subtype = MediaEncodingSubtypes.Vp9 }
            : throw new NotSupportedException("Codec de vídeo indisponível no motor avançado.");
        if (HasAttribute(native, VideoSize))
        {
            native.GetUINT64(VideoSize, out var dimensions);
            video.Width = (uint)(dimensions >> 32);
            video.Height = (uint)dimensions;
        }
        if (HasAttribute(native, VideoRate))
        {
            native.GetUINT64(VideoRate, out var ratio);
            video.FrameRate.Numerator = (uint)(ratio >> 32);
            video.FrameRate.Denominator = (uint)ratio;
        }
        var fallback = container?.MediaFoundationValues();
        for (var index = 0; index < VideoAttributes.Length; index++)
        {
            var property = VideoAttributes[index];
            var value = 0;
            if (HasAttribute(native, property)) native.GetUINT32(property, out value);
            if (value <= 0 && fallback is not null && index < fallback.Length) value = (int)fallback[index];
            if (value > 0) video.Properties[property] = (uint)value;
        }
        if (HasAttribute(native, SequenceHeader))
        {
            native.GetBlobSize(SequenceHeader, out var bytes);
            if (bytes is > 0 and <= 65536)
            {
                var header = new byte[bytes];
                native.GetBlob(SequenceHeader, header, bytes, out _);
                video.Properties[SequenceHeader] = header;
            }
        }
        return video;
    }

    private void OnStarting(MediaStreamSource sender, MediaStreamSourceStartingEventArgs args)
    {
        lock (gate)
        {
            if (disposed || (started && args.Request.StartPosition is null)) return;
            try
            {
                var start = started ? ToSourceTime(args.Request.StartPosition!.Value) : Start;
                if (started)
                {
                    var replacement = new PlayerPcmSource(path, start, settings, Volatile.Read(ref sound));
                    pcm.Dispose();
                    pcm = replacement;
                }
                PlayerMfMedia.Seek(decoder, start);

                var origin = ToPlaybackTime(start);
                audioStart = origin.Ticks;
                audioFrames = 0;
                started = true;
                args.Request.SetActualStartPosition(origin);
            }
            catch (Exception error) when (error is not OutOfMemoryException) { Fail(sender, error); }
        }
    }

    private void OnSampleRequested(MediaStreamSource sender, MediaStreamSourceSampleRequestedEventArgs args)
    {
        lock (gate)
        {
            if (disposed) return;
            try
            {
                args.Request.Sample = args.Request.StreamDescriptor is AudioStreamDescriptor ? ReadAudio() : ReadVideo();
            }
            catch (Exception error) when (error is not OutOfMemoryException) { Fail(sender, error); }
        }
    }

    private MediaStreamSample? ReadAudio()
    {
        pcm.Sound = Volatile.Read(ref sound);
        pcm.Analyze = Volatile.Read(ref analyze) != 0;
        var bytes = pcm.Read(pcmBlock, CancellationToken.None);
        if (bytes == 0) return null;
        Volatile.Write(ref peak, pcm.Peak);
        Volatile.Write(ref rms, pcm.Rms);
        Volatile.Write(ref spectrum, pcm.Analyze ? pcm.Spectrum : null);
        var rate = pcm.Format.SampleRate;
        var ticks = audioStart + audioFrames * TimeSpan.TicksPerSecond / rate;
        audioFrames += bytes / pcm.Format.BlockAlign;
        var end = audioStart + audioFrames * TimeSpan.TicksPerSecond / rate;
        // O Windows detém o buffer até terminar de consumir a amostra.
        var sample = MediaStreamSample.CreateFromBuffer(pcmBlock.AsSpan(0, bytes).ToArray().AsBuffer(), TimeSpan.FromTicks(ticks));
        sample.Duration = TimeSpan.FromTicks(end - ticks);
        return sample;
    }

    private MediaStreamSample? ReadVideo()
    {
        while (true)
        {
            decoder.ReadSample(videoStream, 0, out _, out var flags, out var timestamp, out var packet);
            try
            {
                if ((flags & MF_SOURCE_READER_FLAG.MF_SOURCE_READERF_ENDOFSTREAM) != 0) return null;
                if ((flags & (MF_SOURCE_READER_FLAG.MF_SOURCE_READERF_ERROR | MF_SOURCE_READER_FLAG.MF_SOURCE_READERF_CURRENTMEDIATYPECHANGED)) != 0)
                    throw new InvalidDataException("A trilha de vídeo mudou durante a reprodução.");
                if (packet is null) continue;

                packet.ConvertToContiguousBuffer(out var buffer);
                try
                {
                    buffer.Lock(out var pointer, out _, out var length);
                    try
                    {
                        if (length is <= 0 or > 64 * 1024 * 1024) throw new InvalidDataException("Pacote de vídeo inválido.");
                        var data = new byte[length];
                        Marshal.Copy(pointer, data, 0, data.Length);
                        var sample = MediaStreamSample.CreateFromBuffer(data.AsBuffer(), ToPlaybackTime(TimeSpan.FromTicks((long)timestamp)));
                        long ticks;
                        try { packet.GetSampleDuration(out ticks); }
                        catch (COMException error) when (error.HResult == unchecked((int)0xc00d36c9)) { ticks = 0; }
                        sample.Duration = ToPlaybackTime(ticks > 0 ? TimeSpan.FromTicks(ticks) : videoFrameDuration);
                        if (HasAttribute(packet, KeyFrame))
                        {
                            packet.GetUINT32(KeyFrame, out var key);
                            sample.KeyFrame = key != 0;
                        }
                        if (HasAttribute(packet, DecodeTimestamp))
                        {
                            packet.GetUINT64(DecodeTimestamp, out var dts);
                            sample.DecodeTimestamp = ToPlaybackTime(TimeSpan.FromTicks(dts));
                        }
                        return sample;
                    }
                    finally { buffer.Unlock(); }
                }
                finally { Marshal.ReleaseComObject(buffer); }
            }
            finally { if (packet is not null) Marshal.ReleaseComObject(packet); }
        }
    }

    private static bool HasAttribute(IMFAttributes attributes, Guid attribute)
    {
        attributes.GetCount(out var count);
        for (var i = 0; i < count; i++)
        {
            attributes.GetItemByIndex(i, out var key, IntPtr.Zero);
            if (key == attribute) return true;
        }
        return false;
    }

    private void Fail(MediaStreamSource sender, Exception error)
    {
        Volatile.Write(ref failure, error);
        sender.NotifyError(MediaStreamSourceErrorStatus.Other);
    }

    public void Dispose()
    {
        lock (gate)
        {
            if (disposed) return;
            disposed = true;
            Source.Starting -= OnStarting;
            Source.SampleRequested -= OnSampleRequested;
            pcm.Dispose();
            Marshal.ReleaseComObject(decoder);
        }
    }
}
