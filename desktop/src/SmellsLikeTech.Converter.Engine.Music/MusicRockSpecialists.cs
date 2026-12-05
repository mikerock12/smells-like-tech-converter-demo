using System.Numerics;
using System.Security.Cryptography;
using System.Text.Json;
using MathNet.Numerics.IntegralTransforms;
using Microsoft.ML.OnnxRuntime;
using Microsoft.ML.OnnxRuntime.Tensors;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Music;

namespace SmellsLikeTech.Converter.Engine.Music;

internal sealed record RockSpecialist(string Id, string File, long Bytes, string Sha256, int Window, int Bins,
    int Frames, int Samples, float Compensation, bool ScNet, bool RemoveLowestBins)
{
    private string PathToModel => Path.Combine(Path.GetDirectoryName(typeof(RockSpecialist).Assembly.Location)!,
        "Modelos", File);

    public bool IsInstalled => new FileInfo(PathToModel) is { Exists: true } info && info.Length == Bytes;

    public async Task<byte[]> LoadAsync(CancellationToken token)
    {
        if (!IsInstalled)
            throw new ConversionException("model_missing", $"O especialista {Id} não está instalado.");
        byte[] weights = await System.IO.File.ReadAllBytesAsync(PathToModel, token);
        if (weights.LongLength != Bytes || Convert.ToHexStringLower(SHA256.HashData(weights)) != Sha256)
            throw new ConversionException("model_mismatch", $"Os pesos de {Id} não conferem com o SHA-256 esperado.");
        return weights;
    }

}

internal static class MusicRockSpecialists
{
    private const int Hop = 1024;
    private const int Transition = 8 * Hop;
    internal static readonly RockSpecialist Drums;
    internal static readonly RockSpecialist Vocals;

    static MusicRockSpecialists()
    {
        using var stream = typeof(MusicRockSpecialists).Assembly.GetManifestResourceStream("rock-specialists.json")
            ?? throw new InvalidDataException("Manifesto dos especialistas do Rock Precision ausente.");
        var entries = JsonSerializer.Deserialize<Dictionary<string, RockSpecialist>>(stream, JsonSerializerOptions.Web)
            ?? throw new InvalidDataException("Manifesto dos especialistas do Rock Precision inválido.");
        Drums = entries["drums"];
        Vocals = entries["vocals"];
    }

    public static void Extract(string wav, string output, RockSpecialist model, byte[] weights, CancellationToken token)
    {
        using var source = new MappedWavSource(wav);
        using var writer = new StreamingWavWriter(output, 2, MusicSeparation.ModelRate);
        using var options = new SessionOptions
        {
            GraphOptimizationLevel = GraphOptimizationLevel.ORT_ENABLE_ALL,
            IntraOpNumThreads = Math.Min(2, Core.Jobs.InferenceProcessors.InferenceThreads()),
            EnableCpuMemArena = false,
        };
        using var session = new InferenceSession(weights, options);
        string inputName = model.ScNet ? "mix_spec" : "input";
        string outputName = model.ScNet ? "stems_spec" : "output";
        int[] inputShape = [1, 4, model.Bins, model.Frames];
        int[] outputShape = model.ScNet ? [1, 4, 4, model.Bins, model.Frames] : inputShape;
        if (!Matches(session.InputMetadata, inputName, inputShape) || !Matches(session.OutputMetadata, outputName, outputShape))
            throw new ConversionException("model_mismatch", $"O formato do especialista {model.Id} diverge do manifesto.");

        using var runOptions = new RunOptions();
        using var registration = token.Register(() => runOptions.Terminate = true);
        var stft = new SpectralBlock(model);
        var spectrum = new float[4 * model.Bins * model.Frames];
        var named = NamedOnnxValue.CreateFromTensor(inputName, new DenseTensor<float>(spectrum, inputShape));
        int margin = model.Window / 2;
        int valid = model.Samples - 2 * margin;
        int step = valid - Transition;
        var scratch = new float[model.Samples];
        float[][] pcm = [new float[stft.Length], new float[stft.Length]];
        float[][] result = [new float[stft.Length], new float[stft.Length]];
        float[][] carry = [new float[Transition], new float[Transition]];

        for (long start = 0; start < source.Frames; start += step)
        {
            token.ThrowIfCancellationRequested();
            long position = start - margin;
            long first = Math.Max(0, position);
            int count = (int)(Math.Min(source.Frames, position + model.Samples) - first);
            for (int c = 0; c < 2; c++)
            {
                Array.Clear(pcm[c]);
                source.Copy(c, first, count, scratch);
                Array.Copy(scratch, 0, pcm[c], (int)(first - position), count);
            }
            stft.Analyze(pcm, spectrum, token);
            var (mean, deviation) = model.ScNet ? Normalize(spectrum) : (0f, 1f);
            try
            {
                using var outputs = session.Run([named], [outputName], runOptions);
                if (outputs.Single().AsTensor<float>() is not DenseTensor<float> prediction ||
                    !prediction.Dimensions.SequenceEqual(outputShape))
                    throw new ConversionException("model_output", "O especialista retornou um tensor incompatível.");
                stft.Synthesize(prediction.Buffer.Span[..spectrum.Length], result, mean, deviation, token);
            }
            catch (OnnxRuntimeException) when (token.IsCancellationRequested)
            {
                token.ThrowIfCancellationRequested();
                throw;
            }

            bool last = start + valid >= source.Frames;
            int ready = last ? (int)(source.Frames - start) : step;
            for (int c = 0; c < 2; c++)
            {
                for (int i = 0; i < ready; i++)
                {
                    var v = result[c][margin + i] * model.Compensation;
                    result[c][margin + i] = start > 0 && i < Transition
                        ? carry[c][i] + v * (i / (Transition - 1f))
                        : v;
                }
                if (!last)
                    for (int i = 0; i < Transition; i++)
                        carry[c][i] = result[c][margin + step + i] * model.Compensation * (1 - i / (Transition - 1f));
            }
            writer.Write(result, margin, ready);
            if (last) break;
        }
    }

    public static void ReplaceDrums(string path, string otherPath, string prediction, float blend, CancellationToken token)
    {
        var newDrums = path + ".tmp";
        var newOther = otherPath + ".tmp";
        {
            using var drums = new MappedWavSource(path);
            using var other = new MappedWavSource(otherPath);
            using var estimated = new MappedWavSource(prediction);
            using var drumWriter = new StreamingWavWriter(newDrums, 2, MusicSeparation.ModelRate);
            using var otherWriter = new StreamingWavWriter(newOther, 2, MusicSeparation.ModelRate);
            if (drums.Frames != other.Frames || drums.Frames != estimated.Frames)
                throw new InvalidDataException("Duração incompatível da bateria estimada.");
            float[][] a = [new float[8192], new float[8192]], b = [new float[8192], new float[8192]];
            var sample = new float[8192];
            for (long start = 0; start < drums.Frames; start += sample.Length)
            {
                token.ThrowIfCancellationRequested();
                int n = (int)Math.Min(sample.Length, drums.Frames - start);
                for (int c = 0; c < 2; c++)
                {
                    drums.Copy(c, start, n, a[c]);
                    other.Copy(c, start, n, b[c]);
                    estimated.Copy(c, start, n, sample);
                    for (int i = 0; i < n; i++)
                    {
                        float delta = blend * (sample[i] - a[c][i]);
                        a[c][i] += delta;
                        b[c][i] -= delta;
                    }
                }
                drumWriter.Write(a, 0, n);
                otherWriter.Write(b, 0, n);
            }
        }
        File.Move(newDrums, path, overwrite: true);
        File.Move(newOther, otherPath, overwrite: true);
    }

    public static void Complement(string original, string estimate, string output, CancellationToken token)
    {
        using var parent = new MappedWavSource(original);
        using var child = new MappedWavSource(estimate);
        using var writer = new StreamingWavWriter(output, 2, MusicSeparation.ModelRate);
        if (parent.Frames != child.Frames)
            throw new InvalidDataException("Duração incompatível das vozes.");
        float[][] pcm = [new float[8192], new float[8192]];
        var other = new float[8192];
        for (long start = 0; start < parent.Frames; start += other.Length)
        {
            token.ThrowIfCancellationRequested();
            int count = (int)Math.Min(parent.Frames - start, other.Length);
            for (int c = 0; c < 2; c++)
            {
                parent.Copy(c, start, count, pcm[c]);
                child.Copy(c, start, count, other);
                for (int i = 0; i < count; i++) pcm[c][i] -= other[i];
            }
            writer.Write(pcm, 0, count);
        }
    }

    private static bool Matches(IReadOnlyDictionary<string, NodeMetadata> meta, string name, int[] shape) =>
        meta.TryGetValue(name, out var m) && m.ElementType == typeof(float) && m.Dimensions.Length == shape.Length &&
        (m.Dimensions[0] == 1 || m.Dimensions[0] < 0) && m.Dimensions.Skip(1).SequenceEqual(shape.Skip(1));

    private static (float Mean, float Deviation) Normalize(float[] spectrum)
    {
        double sum = 0, squares = 0;
        foreach (float x in spectrum)
        {
            sum += x;
            squares += (double)x * x;
        }
        var mean = (float)(sum / spectrum.Length);
        var sd = (float)Math.Sqrt(Math.Max(0, squares - sum * sum / spectrum.Length) / (spectrum.Length - 1));
        // O SCNet usa FFT escalada por 1/64. Aqui a FFT e o desvio têm escala 64 vezes maior.
        for (int i = 0; i < spectrum.Length; i++) spectrum[i] = (spectrum[i] - mean) / (sd + 0.00064f);
        return (mean, sd);
    }

    private sealed class SpectralBlock(RockSpecialist model)
    {
        private readonly double[] window = Enumerable.Range(0, model.Window)
            .Select(i => model.ScNet ? 1 : 0.5 - 0.5 * Math.Cos(2 * Math.PI * i / model.Window)).ToArray();
        private readonly Complex[] bins = new Complex[model.Window];
        private readonly double[] reconstructed = new double[(model.Frames - 1) * Hop + model.Window];
        private readonly double[] norm = new double[(model.Frames - 1) * Hop + model.Window];
        public int Length => (model.Frames - 1) * Hop;

        private int Index(int channelPart, int band, int time) =>
            (channelPart * model.Bins + band) * model.Frames + time;

        public void Analyze(float[][] pcm, float[] spectrum, CancellationToken token)
        {
            int half = model.Window / 2;
            for (int c = 0; c < 2; c++)
            for (int frame = 0; frame < model.Frames; frame++)
            {
                token.ThrowIfCancellationRequested();
                int offset = frame * Hop - half;
                for (int i = 0; i < bins.Length; i++)
                {
                    int sample = Math.Abs(offset + i);
                    if (sample >= Length) sample = 2 * (Length - 1) - sample;
                    bins[i] = new Complex(pcm[c][sample] * window[i], 0);
                }
                Fourier.Forward(bins, FourierOptions.Matlab);
                for (int bin = 0; bin < model.Bins; bin++)
                {
                    var z = model.RemoveLowestBins && bin < 3 ? Complex.Zero : bins[bin];
                    spectrum[Index(2 * c, bin, frame)] = (float)z.Real;
                    spectrum[Index(2 * c + 1, bin, frame)] = (float)z.Imaginary;
                }
            }
        }

        public void Synthesize(ReadOnlySpan<float> spectrum, float[][] pcm, float mean, float deviation, CancellationToken token)
        {
            Array.Clear(norm);
            int half = model.Window / 2;
            for (int c = 0; c < 2; c++)
            {
                Array.Clear(reconstructed);
                for (int frame = 0; frame < model.Frames; frame++)
                {
                    token.ThrowIfCancellationRequested();
                    Array.Clear(bins);
                    for (int bin = 0; bin < model.Bins; bin++)
                    {
                        var re = spectrum[Index(2 * c, bin, frame)] * deviation + mean;
                        var im = spectrum[Index(2 * c + 1, bin, frame)] * deviation + mean;
                        if (!float.IsFinite(re) || !float.IsFinite(im))
                            throw new ConversionException("model_output", "O especialista retornou áudio inválido.");
                        bins[bin] = new Complex(re, bin == 0 || bin == half ? 0 : im);
                        if (bin > 0 && bin < half) bins[model.Window - bin] = Complex.Conjugate(bins[bin]);
                    }
                    Fourier.Inverse(bins, FourierOptions.Matlab);
                    int offset = frame * Hop;
                    for (int i = 0; i < bins.Length; i++)
                    {
                        reconstructed[offset + i] += bins[i].Real * window[i];
                        if (c == 0) norm[offset + i] += window[i] * window[i];
                    }
                }
                for (int i = 0; i < Length; i++) pcm[c][i] = (float)(reconstructed[i + half] / norm[i + half]);
            }
        }
    }
}
