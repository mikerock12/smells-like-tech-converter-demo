using System.Security.Cryptography;
using System.Text.Json;
using Microsoft.ML.OnnxRuntime;
using Microsoft.ML.OnnxRuntime.Tensors;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Music;

namespace SmellsLikeTech.Converter.Engine.Music;

internal static class MusicRockGuitar
{
    public const string Id = "slt-guitarra-base-solo-v1";
    private const int Window = 1024, Hop = 256, Frames = 257, Bins = Window / 2 + 1;
    private const int Block = (Frames - 1) * Hop, Context = 36 * Hop, Step = Block - 2 * Context;
    private const string Input = "espectro", Output = "mascara_base";
    private static readonly int[] InputShape = [1, 3 * Bins, Frames];
    private static readonly int[] OutputShape = [1, 4 * Bins, Frames];
    private static readonly (long Bytes, string Sha256) Manifest = ReadManifest();
    private static string ModelPath => Path.Combine(
        Path.GetDirectoryName(typeof(MusicRockGuitar).Assembly.Location)!, "Modelos", $"{Id}.onnx");

    public static IReadOnlyList<MusicStemDefinition> Stems { get; } =
        [new("guitarra_base", "Guitarra base", ["guitarra"]), new("guitarra_solo", "Guitarra solo", ["guitarra"])];

    public static bool IsInstalled => MusicNative.HasComplexStft &&
        new FileInfo(ModelPath) is { Exists: true } file && file.Length == Manifest.Bytes;

    public static async Task<byte[]> LoadAsync(CancellationToken token)
    {
        if (!IsInstalled)
            throw new ConversionException("model_missing", "O separador experimental de guitarra não está instalado.");
        byte[] model = await File.ReadAllBytesAsync(ModelPath, token);
        if (model.LongLength != Manifest.Bytes || Convert.ToHexStringLower(SHA256.HashData(model)) != Manifest.Sha256)
            throw new ConversionException("model_mismatch", "Os pesos do separador de guitarra não conferem com o SHA-256 esperado.");
        return model;
    }

    public static void Separate(string input, string basePath, string soloPath, byte[] model, CancellationToken token)
    {
        using var source = new MappedWavSource(input);
        using var baseWriter = new StreamingWavWriter(basePath, 2, MusicSeparation.ModelRate);
        using var soloWriter = new StreamingWavWriter(soloPath, 2, MusicSeparation.ModelRate);
        using var stft = new MusicNative.ComplexStft(Window, Hop, Block);
        using var options = new SessionOptions
        {
            GraphOptimizationLevel = GraphOptimizationLevel.ORT_ENABLE_ALL,
            IntraOpNumThreads = Math.Min(2, Core.Jobs.InferenceProcessors.InferenceThreads()),
        };
        using var session = new InferenceSession(model, options);
        if (!TensorMatches(session.InputMetadata, Input, InputShape) || !TensorMatches(session.OutputMetadata, Output, OutputShape))
            throw new ConversionException("model_mismatch", "Os tensores do separador de guitarra divergem do manifesto.");
        using var runOptions = new RunOptions();
        using var registration = token.Register(() => runOptions.Terminate = true);
        var spectrum = new float[stft.SpectrumSize];
        var mask = new float[spectrum.Length];
        var features = new float[3 * Bins * Frames];
        var inputTensor = NamedOnnxValue.CreateFromTensor(Input, new DenseTensor<float>(features, InputShape));
        var scratch = new float[Block];
        float[][] pcm = [new float[Block], new float[Block]];
        float[][] rhythm = [new float[Block], new float[Block]];

        for (long start = 0; start < source.Frames; start += Step)
        {
            token.ThrowIfCancellationRequested();
            long first = Math.Max(0, start - Context);
            int offset = (int)(first - (start - Context));
            int count = (int)Math.Min(Block - offset, source.Frames - first);
            for (int c = 0; c < pcm.Length; c++)
            {
                Array.Clear(pcm[c]);
                source.Copy(c, first, count, scratch);
                Array.Copy(scratch, 0, pcm[c], offset, count);
            }
            stft.Analyze(pcm[0], pcm[1], spectrum);
            Features(spectrum, features);
            try
            {
                using var result = session.Run([inputTensor], [Output], runOptions);
                if (result.Single().AsTensor<float>() is not DenseTensor<float> prediction ||
                    !prediction.Dimensions.SequenceEqual(OutputShape))
                    throw new ConversionException("model_output", "O separador de guitarra devolveu dimensões inválidas.");
                FillMask(prediction.Buffer.Span, mask);
            }
            catch (OnnxRuntimeException) when (token.IsCancellationRequested)
            {
                token.ThrowIfCancellationRequested();
                throw;
            }
            token.ThrowIfCancellationRequested();
            stft.Synthesize(spectrum, mask, rhythm[0], rhythm[1]);
            int frames = (int)Math.Min(Step, source.Frames - start);
            for (int c = 0; c < pcm.Length; c++)
            for (int i = Context; i < Context + frames; i++)
                pcm[c][i] -= rhythm[c][i];
            baseWriter.Write(rhythm, Context, frames);
            soloWriter.Write(pcm, Context, frames);
        }
    }

    private static void Features(float[] spectrum, float[] features)
    {
        for (int t = 0; t < Frames; t++)
        {
            double power = 0;
            for (int f = 0; f < Bins; f++)
            {
                int i = (t * Bins + f) * 4;
                float l = spectrum[i], li = spectrum[i + 1], r = spectrum[i + 2], ri = spectrum[i + 3];
                float left = l * l + li * li, right = r * r + ri * ri;
                var side = (l - r) * (l - r) + (li - ri) * (li - ri);
                power += left + right;
                features[f * Frames + t] = MathF.Sqrt(left);
                features[(Bins + f) * Frames + t] = MathF.Sqrt(right);
                features[(2 * Bins + f) * Frames + t] = MathF.Sqrt(side);
            }
            float scale = (float)Math.Sqrt(power / (2 * Bins)) + 1e-5f;
            for (int f = 0; f < 3 * Bins; f++)
            {
                int i = f * Frames + t;
                features[i] = MathF.Log(1 + features[i] / scale);
            }
        }
    }

    private static void FillMask(ReadOnlySpan<float> values, float[] mask)
    {
        for (int t = 0; t < Frames; t++)
        for (int f = 0; f < Bins; f++)
        for (int c = 0; c < 2; c++)
        {
            float gain = values[(c * Bins + f) * Frames + t];
            float phase = values[((c + 2) * Bins + f) * Frames + t];
            if (!float.IsFinite(gain) || !float.IsFinite(phase))
                throw new ConversionException("model_output", "O separador de guitarra devolveu um valor inválido.");
            int i = (t * Bins + f) * 4 + 2 * c;
            mask[i] = gain;
            mask[i + 1] = phase;
        }
    }

    private static bool TensorMatches(IReadOnlyDictionary<string, NodeMetadata> meta, string name, int[] shape) =>
        meta.TryGetValue(name, out var t) && t.ElementType == typeof(float) && t.Dimensions.SequenceEqual(shape);

    private static (long, string) ReadManifest()
    {
        using var stream = typeof(MusicRockGuitar).Assembly.GetManifestResourceStream($"{Id}.json")
            ?? throw new InvalidDataException("Manifesto do separador de guitarra ausente.");
        using var document = JsonDocument.Parse(stream);
        var m = document.RootElement;
        long bytes = m.GetProperty("bytes").GetInt64();
        var sha = m.GetProperty("sha256").GetString() ?? "";
        if (m.GetProperty("id").GetString() != Id || m.GetProperty("file").GetString() != $"{Id}.onnx" ||
            bytes is <= 0 or >= 16_000_000 || sha.Length != 64 || !sha.All(Uri.IsHexDigit) ||
            m.GetProperty("sampleRate").GetInt32() != MusicSeparation.ModelRate ||
            m.GetProperty("window").GetInt32() != Window || m.GetProperty("hop").GetInt32() != Hop ||
            m.GetProperty("frames").GetInt32() != Frames)
            throw new InvalidDataException("Manifesto do separador de guitarra incompatível.");
        return (bytes, sha);
    }
}
