using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;
using NAudio.CoreAudioApi;
using NAudio.Wave;

namespace SmellsLikeTech.Converter.Desktop.Services;

internal enum PlayerPitchMode : uint { Preserve, FollowTempo, Independent }

internal readonly record struct PlayerTempoSettings(double Speed, PlayerPitchMode Mode, double Semitones, int OutputRate = 0, int AudioTrack = 0, int VideoTrack = 0);

/// <summary>Streams Media Foundation PCM through the Rust tempo and pitch processor.</summary>
internal sealed class PlayerPcmSource : IDisposable
{
    public const int Block = 2048;
    private const string Library = "slt_player";
    private readonly WaveStream reader;
    private readonly WaveFormat inputFormat;
    private readonly bool downmix;
    private readonly string path;
    private readonly double sourceSecondsPerFrame;
    private long framesDelivered;
    private float? tagGain;
    private readonly TempoHandle tempo;
    private readonly byte[] input;
    private readonly float[] samples;
    private readonly nint inputPointer;
    private readonly nint outputPointer;
    private int pendingFrames;
    private int pendingOffset;
    private bool finished;
    private readonly PlayerSound? sound;
    private PlayerSoundSettings soundSettings;
    private float[]? spectrumPcm;
    private long nextSpectrum;

    private sealed class TempoHandle() : SafeHandleZeroOrMinusOneIsInvalid(true)
    {
        protected override bool ReleaseHandle()
        {
            slt_player_tempo_drop(handle);
            return true;
        }
    }

    [DllImport(Library, ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern TempoHandle slt_player_dsp_pcm_new(uint inputRate, uint outputRate, nuint channels, double speed, PlayerPitchMode mode, double semitones);
    [DllImport(Library, ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern nint slt_player_tempo_input(TempoHandle handle);
    [DllImport(Library, ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern nint slt_player_tempo_output(TempoHandle handle);
    [DllImport(Library, ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern nuint slt_player_tempo_push(TempoHandle handle, nuint frames);
    [DllImport(Library, ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern void slt_player_tempo_finish(TempoHandle handle);
    [DllImport(Library, ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern nuint slt_player_tempo_read(TempoHandle handle);
    [DllImport(Library, ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern void slt_player_tempo_drop(nint handle);

    [DllImport(Library, ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern uint slt_player_dsp_mixdown([In, Out] float[] samples, nuint frames, nuint channels, float center, float lfe);

    [DllImport(Library, ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern float slt_player_dsp_tag_gain([In] byte[] bytes, nuint size);

    [DllImport(Library, ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern void slt_player_dsp_fade([In, Out] float[] pcm, nuint frames, nuint channels, double position,
        double step, double duration, double fadeIn, double fadeOut);

    public PlayerPcmSource(string path, TimeSpan position, PlayerTempoSettings settings, PlayerSoundSettings soundSettings)
    {
        this.path = path;
        this.soundSettings = soundSettings;
        reader = OpenReader(path, settings.AudioTrack);
        TempoHandle? opened = null;
        try
        {
            inputFormat = reader.WaveFormat;
            if (inputFormat.Encoding != WaveFormatEncoding.IeeeFloat || inputFormat.BitsPerSample != 32
                || inputFormat.Channels is < 1 or > 8 || inputFormat.SampleRate is < 8000 or > 192000)
                throw new NotSupportedException("Formato PCM da Media Foundation incompatível.");
            downmix = inputFormat.Channels is 1 or 3 or 4 or 5 or 6 or 8;
            var rate = settings.OutputRate == 0 ? inputFormat.SampleRate : settings.OutputRate;
            Format = WaveFormat.CreateIeeeFloatWaveFormat(rate, downmix ? 2 : inputFormat.Channels);
            sourceSecondsPerFrame = settings.Speed / rate;
            Duration = reader.TotalTime;
            Start = position >= Duration ? Duration : position;
            if (Start > TimeSpan.Zero) reader.CurrentTime = Start;
            tempo = opened = slt_player_dsp_pcm_new((uint)inputFormat.SampleRate, (uint)settings.OutputRate,
                (nuint)inputFormat.Channels, settings.Speed, settings.Mode, settings.Semitones);
            if (tempo.IsInvalid) throw new NotSupportedException("Unsupported tempo or pitch.");
            inputPointer = slt_player_tempo_input(tempo);
            outputPointer = slt_player_tempo_output(tempo);
            input = new byte[Block * inputFormat.BlockAlign];
            samples = new float[Block * Math.Max(SourceChannels, Format.Channels) + 2];
            if (Format.Channels == 2) sound = new PlayerSound(Format.SampleRate);
        }
        catch
        {
            opened?.Dispose();
            reader.Dispose();
            throw;
        }
    }

    /// <summary>
    /// A Media Foundation primeiro, por ser leve e ter os decodificadores do Windows; o que ela
    /// recusa, ou entrega num formato que o processador não aceita, vai pelo FFmpeg.
    /// </summary>
    internal static WaveStream OpenReader(string path, int track)
    {
        WaveStream? windows = null;
        try
        {
            windows = track == 0
                ? new MediaFoundationReader(path, new MediaFoundationReader.MediaFoundationReaderSettings { RequestFloatOutput = true })
                : new PlayerMfAudioTrack(path, track);
            var format = windows.WaveFormat;
            if (format.Encoding == WaveFormatEncoding.IeeeFloat && format.BitsPerSample == 32
                && format.Channels is >= 1 and <= 8 && format.SampleRate is >= 8000 and <= 192000 && windows.TotalTime > TimeSpan.Zero)
                return windows;
        }
        catch (Exception error) when (error is COMException or InvalidDataException or NotSupportedException or ArgumentException or IOException) { }
        windows?.Dispose();
        return PlayerFfmpegAudioStream.TryOpen(path, track) ?? throw new NotSupportedException("Nem o Windows nem o FFmpeg leram o áudio deste arquivo.");
    }

    public WaveFormat Format { get; }
    public int SourceChannels => inputFormat.Channels;
    public TimeSpan Duration { get; }
    public TimeSpan Start { get; }

    public PlayerSoundSettings Sound { set => Volatile.Write(ref soundSettings, value); }
    public float Peak { get; private set; }
    public float Rms { get; private set; }
    public bool Analyze { get; set; }
    public float[]? Spectrum { get; private set; }

    public int Read(byte[] output, CancellationToken cancellation)
    {
        if (output.Length < Block * Format.BlockAlign) throw new ArgumentException("PCM block too small", nameof(output));
        while (true)
        {
            cancellation.ThrowIfCancellationRequested();
            var frames = checked((int)slt_player_tempo_read(tempo));
            if (frames > 0)
            {
                var count = frames * Format.BlockAlign;
                Marshal.Copy(outputPointer, samples, 0, frames * SourceChannels);
                var current = Volatile.Read(ref soundSettings);
                if (downmix && slt_player_dsp_mixdown(samples, (nuint)frames, (nuint)SourceChannels,
                    current.Enabled ? current.Center : 1, current.Enabled ? current.Lfe : 0) == 0)
                    throw new InvalidDataException("Não foi possível reduzir os canais para estéreo.");
                if (sound is { } effect)
                {
                    if (current.Enabled && current.Normalize) tagGain ??= ReadTagGain(path);
                    effect.Configure(current, tagGain ?? 0);
                    if (current.Enabled)
                    {
                        effect.Process(samples, frames);
                        Peak = samples[frames * 2];
                        Rms = samples[frames * 2 + 1];
                    }
                    else Peak = Rms = 0;
                }
                if (current.Enabled && (current.FadeIn > 0 || current.FadeOut > 0))
                    slt_player_dsp_fade(samples, (nuint)frames, (nuint)Format.Channels,
                        Start.TotalSeconds + framesDelivered * sourceSecondsPerFrame, sourceSecondsPerFrame,
                        Duration.TotalSeconds, current.FadeIn, current.FadeOut);
                framesDelivered += frames;
                UpdateSpectrum(frames);
                Buffer.BlockCopy(samples, 0, output, 0, count);
                return count;
            }
            if (finished) return 0;
            if (pendingFrames == 0)
            {
                var count = reader.Read(input, 0, input.Length);
                if (count == 0)
                {
                    finished = true;
                    slt_player_tempo_finish(tempo);
                    continue;
                }
                if (count % inputFormat.BlockAlign != 0 || !inputFormat.Equals(reader.WaveFormat)) throw new InvalidDataException("PCM format changed.");
                pendingFrames = count / inputFormat.BlockAlign;
                pendingOffset = 0;
            }
            Buffer.BlockCopy(input, pendingOffset * inputFormat.BlockAlign, samples, 0, pendingFrames * inputFormat.BlockAlign);
            Marshal.Copy(samples, 0, inputPointer, pendingFrames * SourceChannels);
            var consumed = checked((int)slt_player_tempo_push(tempo, (nuint)pendingFrames));
            if (consumed == 0) throw new InvalidDataException("PCM processor stopped accepting frames.");
            pendingFrames -= consumed;
            pendingOffset += consumed;
        }
    }

    private static float ReadTagGain(string path)
    {
        try
        {
            using var stream = File.OpenRead(path);
            var bytes = new byte[(int)Math.Min(stream.Length, 1024 * 1024)];
            var count = stream.ReadAtLeast(bytes, bytes.Length, false);
            var result = slt_player_dsp_tag_gain(bytes, (nuint)count);
            return float.IsFinite(result) ? result : 0;
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { return 0; }
    }

    private void UpdateSpectrum(int frames)
    {
        if (!Analyze || frames < 512 || Environment.TickCount64 < nextSpectrum) return;
        nextSpectrum = Environment.TickCount64 + 100;
        var channels = Format.Channels;
        var fft = new float[32];
        if (channels != 2 || soundSettings.Enabled == false)
        {
            if (channels != 2) spectrumPcm ??= new float[1024];
            var energy = 0f;
            float peak = 0;
            for (var frame = 0; frame < 512; frame++)
            {
                var cursor = (frames - 512 + frame) * channels;
                var left = samples[cursor];
                var right = channels == 1 ? left : samples[cursor + 1];
                if (channels != 2 && spectrumPcm is { } pcm)
                {
                    pcm[frame * 2] = left;
                    pcm[frame * 2 + 1] = right;
                }
                peak = Math.Max(peak, Math.Max(Math.Abs(left), Math.Abs(right)));
                energy += left * left + right * right;
            }
            Peak = peak;
            Rms = MathF.Sqrt(energy / 1024);
        }
        if (channels == 2) slt_player_dsp_spectrum(samples, (nuint)frames, fft);
        else slt_player_dsp_spectrum(spectrumPcm!, 512, fft);
        Spectrum = fft;
    }

    [DllImport(Library, ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern uint slt_player_dsp_spectrum([In] float[] stereo, nuint frames, [Out] float[] output);

    public void Dispose()
    {
        sound?.Dispose();
        tempo.Dispose();
        reader.Dispose();
    }
}

internal interface IPlayerProcessedAudio : IDisposable
{
    TimeSpan Start { get; }
    TimeSpan Duration { get; }
    TimeSpan Position { get; }
    bool IsPlaying { get; }
    bool IsEnded { get; }
    Exception? Failure { get; }
    int ProcessRate { get; }
    int SourceChannels { get; }
    float Volume { get; set; }
    bool StereoEffectsAvailable { get; }
    float Peak { get; }
    float Rms { get; }
    bool Analyze { set; }
    float[]? Spectrum { get; }
    PlayerSoundSettings Sound { set; }
    void Play();
    void Pause();
}

/// <summary>Fila limitada de PCM e saída WASAPI para a reprodução só de áudio.</summary>
internal sealed class PlayerAdvancedAudio : IPlayerProcessedAudio
{
    private readonly WasapiOut output;
    private readonly PcmQueue queue;
    private readonly CancellationTokenSource stop;
    private readonly PlayerTempoSettings settings;
    private readonly Timer clock;
    private long renderedPosition;
    private Exception? failure;
    private int closed;
    private PlayerSoundSettings sound;
    private float peak;
    private float rms;
    private int analyze;
    private float[]? spectrum;

    private PlayerAdvancedAudio(WasapiOut output, PcmQueue queue, CancellationTokenSource stop,
        TimeSpan start, TimeSpan duration, PlayerTempoSettings settings, PlayerSoundSettings sound, bool stereo, int sourceChannels)
    {
        this.output = output;
        this.queue = queue;
        this.stop = stop;
        this.settings = settings;
        this.sound = sound;
        StereoEffectsAvailable = stereo;
        SourceChannels = sourceChannels;
        Start = start;
        Duration = duration;
        output.PlaybackStopped += (_, args) =>
        {
            if (args.Exception is { } error) Volatile.Write(ref failure, error);
        };
        // Os objetos do WASAPI são da thread que os criou: lidos pela tela, eles falham. O relógio lê fora dela.
        clock = new Timer(_ => ReadClock(), null, 30, 30);
    }

    public static Task<PlayerAdvancedAudio> OpenAsync(string path, TimeSpan start, PlayerTempoSettings settings,
        PlayerSoundSettings sound, CancellationToken cancellation) => Task.Run(() =>
    {
        var stop = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        var token = stop.Token;
        PlayerPcmSource? source = null;
        WasapiOut? output = null;
        try
        {
            token.ThrowIfCancellationRequested();
            source = new PlayerPcmSource(path, start, settings, sound);
            var block = new byte[PlayerPcmSource.Block * source.Format.BlockAlign];
            var queue = new PcmQueue(source.Format);
            var count = 0;
            for (var i = 0; i < 4; i++)
            {
                count = source.Read(block, token);
                if (count == 0) { queue.Complete(); break; }
                queue.Write(block, count);
            }
            token.ThrowIfCancellationRequested();
            output = new WasapiOut(AudioClientShareMode.Shared, useEventSync: true, latency: 60);
            output.Init(queue);
            var playback = new PlayerAdvancedAudio(output, queue, stop, source.Start, source.Duration, settings, sound, source.Format.Channels == 2, source.SourceChannels);
            var ownedSource = source;
            if (count == 0)
            {
                ownedSource.Dispose();
            }
            else
            {
                _ = Task.Run(() => playback.ProduceAsync(ownedSource, block, token), CancellationToken.None);
            }
            return playback;
        }
        catch
        {
            output?.Dispose();
            source?.Dispose();
            stop.Dispose();
            throw;
        }
    }, cancellation);

    public TimeSpan Start { get; }
    public TimeSpan Duration { get; }
    public bool IsPlaying => output.PlaybackState == PlaybackState.Playing;
    public bool IsEnded => queue.Completed && queue.Available == 0 && output.PlaybackState == PlaybackState.Stopped;
    public Exception? Failure => Volatile.Read(ref failure);
    /// <summary>Volume só do Player, aplicado ao PCM: o do WasapiOut mexe no volume geral do Windows.</summary>
    public float Volume { get => queue.Gain; set => queue.Gain = Math.Clamp(value, 0, 1); }
    public PlayerSoundSettings Sound { set => Volatile.Write(ref sound, value); }
    public bool StereoEffectsAvailable { get; }
    public int ProcessRate => queue.WaveFormat.SampleRate;
    public int SourceChannels { get; }
    public int WasapiRate => output.OutputWaveFormat.SampleRate;
    public float Peak => Volatile.Read(ref peak);
    public float Rms => Volatile.Read(ref rms);
    public bool Analyze { set => Volatile.Write(ref analyze, value ? 1 : 0); }
    public float[]? Spectrum => Volatile.Read(ref spectrum);

    public TimeSpan Position
    {
        get
        {
            if (IsEnded && Failure is null) return Duration;
            return TimeSpan.FromTicks(Math.Min(Duration.Ticks, Start.Ticks + Interlocked.Read(ref renderedPosition)));
        }
    }

    private void ReadClock()
    {
        if (Volatile.Read(ref closed) != 0 || !IsPlaying) return;
        try
        {
            var seconds = output.GetPosition() / (double)output.OutputWaveFormat.AverageBytesPerSecond;
            var silence = queue.Silence / (double)queue.WaveFormat.AverageBytesPerSecond;
            var submitted = queue.Consumed / (double)queue.WaveFormat.AverageBytesPerSecond;
            var ticks = TimeSpan.FromSeconds(Math.Clamp(seconds - silence, 0.0, submitted) * settings.Speed).Ticks;
            if (ticks > Interlocked.Read(ref renderedPosition)) Interlocked.Exchange(ref renderedPosition, ticks);
        }
        catch (Exception error) when (error is not OutOfMemoryException)
        {
            if (Volatile.Read(ref closed) == 0) Volatile.Write(ref failure, error);
        }
    }

    public void Play() => output.Play();
    public void Pause() => output.Pause();

    private async Task ProduceAsync(PlayerPcmSource source, byte[] block, CancellationToken token)
    {
        using (source)
        {
            try
            {
                while (!token.IsCancellationRequested)
                {
                    if (queue.Space < block.Length)
                    {
                        await Task.Delay(8, token).ConfigureAwait(false);
                        continue;
                    }
                    source.Sound = Volatile.Read(ref sound);
                    source.Analyze = Volatile.Read(ref analyze) != 0;
                    var count = source.Read(block, token);
                    Volatile.Write(ref peak, source.Peak);
                    Volatile.Write(ref rms, source.Rms);
                    Volatile.Write(ref spectrum, source.Analyze ? source.Spectrum : null);
                    if (count == 0) break;
                    queue.Write(block, count);
                }
            }
            catch (OperationCanceledException) when (token.IsCancellationRequested) { }
            catch (Exception error)
            {
                if (!token.IsCancellationRequested) Volatile.Write(ref failure, error);
            }
            finally { queue.Complete(); }
        }
    }

    public void Dispose()
    {
        if (Interlocked.Exchange(ref closed, 1) != 0) return;
        stop.Cancel();
        queue.Gain = 0;
        // Fechar a saída espera a thread do som: fora da tela, e depois da última leitura do relógio.
        _ = Task.Run(() =>
        {
            using (var quiet = new ManualResetEvent(false))
                if (clock.Dispose(quiet)) quiet.WaitOne(1000);
            try { output.Dispose(); }
            catch (Exception error) when (error is not OutOfMemoryException) { System.Diagnostics.Debug.WriteLine(error); }
            stop.Dispose();
        });
    }

    /// Only the decoder task writes. Only the WASAPI render callback reads.
    private sealed class PcmQueue(WaveFormat format) : IWaveProvider
    {
        private readonly byte[] ring = new byte[PlayerPcmSource.Block * format.BlockAlign * 16];
        private long written;
        private long consumed;
        private long silence;
        private int completed;
        private float gain = 1;
        private float applied = 1;
        public WaveFormat WaveFormat { get; } = format;
        public float Gain { get => Volatile.Read(ref gain); set => Volatile.Write(ref gain, value); }
        public long Available => Volatile.Read(ref written) - Volatile.Read(ref consumed);
        public long Space => ring.Length - Available;
        public long Consumed => Volatile.Read(ref consumed);
        public long Silence => Volatile.Read(ref silence);
        public bool Completed => Volatile.Read(ref completed) != 0;
        public void Complete() => Volatile.Write(ref completed, 1);

        public void Write(byte[] buffer, int count)
        {
            var start = (int)(written % ring.Length);
            var first = Math.Min(count, ring.Length - start);
            Buffer.BlockCopy(buffer, 0, ring, start, first);
            if (first < count) Buffer.BlockCopy(buffer, first, ring, 0, count - first);
            Volatile.Write(ref written, written + count);
        }

        public int Read(byte[] buffer, int offset, int count)
        {
            var atEnd = Completed;
            var bytes = (int)Math.Min(count, Volatile.Read(ref written) - consumed);
            var start = (int)(consumed % ring.Length);
            var first = Math.Min(bytes, ring.Length - start);
            Buffer.BlockCopy(ring, start, buffer, offset, first);
            if (first < bytes) Buffer.BlockCopy(ring, 0, buffer, offset + first, bytes - first);
            Volatile.Write(ref consumed, consumed + bytes);
            ApplyGain(System.Runtime.InteropServices.MemoryMarshal.Cast<byte, float>(buffer.AsSpan(offset, bytes)));
            if (atEnd || bytes == count) return bytes;
            Array.Clear(buffer, offset + bytes, count - bytes);
            Volatile.Write(ref silence, silence + count - bytes);
            return count;
        }

        /// O volume novo entra em rampa ao longo do bloco, sem estalo.
        private void ApplyGain(Span<float> samples)
        {
            var target = Gain;
            if (samples.Length == 0 || applied == 1 && target == 1) return;
            var step = (target - applied) / samples.Length;
            for (var i = 0; i < samples.Length; i++) samples[i] *= applied += step;
            applied = target;
        }
    }
}
