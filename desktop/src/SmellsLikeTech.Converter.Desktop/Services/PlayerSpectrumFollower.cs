using System.Runtime.InteropServices;
using NAudio.Wave;

namespace SmellsLikeTech.Converter.Desktop.Services;

/// <summary>
/// Lê o arquivo ao lado da reprodução, no ponto que está tocando, e mede as bandas do som para o espectro.
/// O tocador do Windows não entrega o som que toca; assim o espectro aparece sem trocar de tocador e
/// segue a posição mesmo com o áudio avançado, cujo processamento anda à frente do que se ouve.
/// Se a leitura falhar, só o espectro perde as bandas reais.
/// </summary>
internal sealed class PlayerSpectrumFollower : IDisposable
{
    public const int Frames = 1024;
    private const double Ahead = .02;
    private readonly CancellationTokenSource stop = new();
    private long target;
    private int playing;
    private float[]? bands;
    private float peak;

    public PlayerSpectrumFollower(string path, int track)
    {
        Completion = Task.Factory.StartNew(() => Run(path, track, stop.Token), CancellationToken.None, TaskCreationOptions.LongRunning, TaskScheduler.Default);
    }

    public Task Completion { get; }
    public float[]? Bands => Volatile.Read(ref bands);
    public float Peak => Volatile.Read(ref peak);

    public void Follow(TimeSpan position, bool isPlaying)
    {
        Volatile.Write(ref target, position.Ticks);
        Volatile.Write(ref playing, isPlaying ? 1 : 0);
    }

    private void Run(string path, int track, CancellationToken token)
    {
        try
        {
            using var reader = PlayerPcmSource.OpenReader(path, track);
            var format = reader.WaveFormat;
            var bytes = new byte[Frames * format.BlockAlign];
            var samples = new float[Frames * format.Channels];
            var stereo = new float[Frames * 2];
            var length = Frames / (double)format.SampleRate;
            var at = 0.0;
            do
            {
                if (Volatile.Read(ref playing) == 0) continue;
                var wanted = TimeSpan.FromTicks(Volatile.Read(ref target)).TotalSeconds + Ahead;
                if (wanted >= reader.TotalTime.TotalSeconds) continue;
                if (wanted < at - .25 || wanted > at + 2)
                {
                    reader.CurrentTime = TimeSpan.FromSeconds(wanted);
                    at = wanted;
                }
                if (wanted < at) continue;
                var frames = 0;
                while (!token.IsCancellationRequested)
                {
                    frames = Fill(reader, bytes) / format.BlockAlign;
                    at += frames / (double)format.SampleRate;
                    if (frames < Frames || at + length > wanted) break;
                }
                if (frames < 512) continue;
                Buffer.BlockCopy(bytes, 0, samples, 0, frames * format.BlockAlign);
                Publish(samples, stereo, frames, format.Channels);
            }
            while (!token.WaitHandle.WaitOne(24));
        }
        catch (Exception error) when (error is not OutOfMemoryException) { Volatile.Write(ref bands, null); }
    }

    private static int Fill(WaveStream reader, byte[] bytes)
    {
        var filled = 0;
        while (filled < bytes.Length)
        {
            var count = reader.Read(bytes, filled, bytes.Length - filled);
            if (count == 0) break;
            filled += count;
        }
        return filled;
    }

    private void Publish(float[] samples, float[] stereo, int frames, int channels)
    {
        var highest = 0f;
        for (var frame = 0; frame < frames; frame++)
        {
            var left = samples[frame * channels];
            var right = channels == 1 ? left : samples[frame * channels + 1];
            stereo[frame * 2] = left;
            stereo[frame * 2 + 1] = right;
            highest = Math.Max(highest, Math.Max(Math.Abs(left), Math.Abs(right)));
        }
        var measured = new float[32];
        slt_player_dsp_spectrum(stereo, (nuint)frames, measured);
        Volatile.Write(ref peak, highest);
        Volatile.Write(ref bands, measured);
    }

    [DllImport("slt_player", ExactSpelling = true, CallingConvention = CallingConvention.Cdecl)]
    private static extern uint slt_player_dsp_spectrum([In] float[] stereo, nuint frames, [Out] float[] output);

    /// <summary>O leitor é da própria thread, que o fecha ao parar.</summary>
    public void Dispose() => stop.Cancel();
}
