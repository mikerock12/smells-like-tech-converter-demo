using System.Security.Cryptography;
using System.Text.Json;
using Microsoft.ML.OnnxRuntime;
using Microsoft.ML.OnnxRuntime.Tensors;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Music;

namespace SmellsLikeTech.Converter.Engine.Music;

internal static class MusicRockDuality
{
    public const string Id = "musetric-duality-kara2-t1100";
    private const string Graph = "duality_kara2_student_core_t1100.onnx";
    private const int Fft = 2048, Hop = 441, Frames = 1100, SpectrumChannels = Fft + 2, FrameWidth = SpectrumChannels * 2;
    private const int Block = (Frames - 1) * Hop, Context = 80 * Hop, Transition = 120 * Hop;
    private const int Usable = Block - 2 * Context, Step = Usable - Transition;
    private const string Input = "stft_repr", Output = "masks";
    private static readonly int[] InputShape = [1, SpectrumChannels, Frames, 2];
    private static readonly int[] OutputShape = [2, SpectrumChannels, Frames, 2];
    private static readonly ModelFile[] Files = LoadManifest();
    private static string ModelFolder => Path.Combine(Path.GetDirectoryName(typeof(MusicRockDuality).Assembly.Location)!, "Modelos");

    internal static IReadOnlyList<MusicStemDefinition> Stems { get; } =
        [new("voz_principal", "Voz principal", ["vozes"]), new("backing_vocal", "Backing vocal", ["vozes"]),
         new("instrumental", "Instrumental", ["bateria", "baixo", "guitarra", "piano", "outros"])];
    internal static IReadOnlyList<MusicStemDefinition> GroupedStems { get; } =
        [new("vozes", "Vozes", ["vozes"]), Stems[2]];

    public static bool IsInstalled => MusicNative.HasComplexStft &&
        Files.All(model => new FileInfo(Path.Combine(ModelFolder, model.Name)) is { Exists: true } info && info.Length == model.Bytes);

    private sealed record ModelFile(string Name, long Bytes, string Sha256);

    public static async Task<InferenceSession> OpenAsync(CancellationToken token)
    {
        if (!IsInstalled)
            throw new ConversionException("model_missing", "O separador de vozes Duality não está instalado.");
        await using var graph = File.OpenRead(Path.Combine(ModelFolder, Graph));
        await using var data = File.OpenRead(Path.Combine(ModelFolder, Graph + ".data"));
        foreach (var (arquivo, manifest) in new[] { (graph, Files[0]), (data, Files[1]) })
        {
            if (arquivo.Length != manifest.Bytes ||
                Convert.ToHexStringLower(await SHA256.HashDataAsync(arquivo, token)) != manifest.Sha256)
                throw new ConversionException("model_mismatch", "Um arquivo de pesos do Duality não confere com o manifesto.");
        }
        using var options = new SessionOptions
        {
            GraphOptimizationLevel = GraphOptimizationLevel.ORT_ENABLE_ALL,
            IntraOpNumThreads = Math.Min(2, Core.Jobs.InferenceProcessors.InferenceThreads()),
            InterOpNumThreads = 1,
            EnableCpuMemArena = false,
            EnableMemoryPattern = false,
        };
        return await Task.Run(() => new InferenceSession(graph.Name, options), token).ConfigureAwait(false);
    }

    public static void Separate(MappedWavSource source, InferenceSession session, IReadOnlyList<StreamingWavWriter> writers,
        IProgress<(string Stage, double Fraction)>? progress, CancellationToken token, bool splitVoice = true)
    {
        if (source.Frames <= 0)
            throw new ConversionException("invalid_wav", "O áudio está vazio.");
        if (!Matches(session.InputMetadata, Input, InputShape) || !Matches(session.OutputMetadata, Output, OutputShape))
            throw new ConversionException("model_mismatch", "As dimensões dos tensores Duality divergem do manifesto.");

        using var stft = new MusicNative.ComplexStft(Fft, Hop, Block);
        using var runOptions = new RunOptions();
        using var registration = token.Register(() => runOptions.Terminate = true);
        var spectrum = new float[stft.SpectrumSize];
        var packed = new float[spectrum.Length];
        var maskVoice = new float[spectrum.Length];
        var maskBacking = new float[spectrum.Length];
        var named = NamedOnnxValue.CreateFromTensor(Input, new DenseTensor<float>(packed, InputShape));
        var positions = new long[Block];
        var scratch = new float[Block];
        float[][] mixture = [new float[Block], new float[Block]];
        float[][] voice = [new float[Block], new float[Block]];
        float[][] backing = [new float[Block], new float[Block]];
        float[][] carryVoice = [new float[Transition], new float[Transition]];
        float[][] carryBacking = [new float[Transition], new float[Transition]];

        for (long start = 0; start < source.Frames; start += Step)
        {
            token.ThrowIfCancellationRequested();
            ReadReflected(source, start - Context, positions, scratch, mixture);
            float peak = 1e-7f;
            foreach (float[] channel in mixture)
                foreach (float sample in channel) peak = Math.Max(peak, Math.Abs(sample));
            float scale = 0.9f / peak;
            for (int c = 0; c < 2; ++c)
            for (int i = 0; i < Block; ++i)
                mixture[c][i] *= scale;
            stft.Analyze(mixture[0], mixture[1], spectrum);
            for (int band = 0; band < SpectrumChannels; ++band)
            for (int t = 0; t < Frames; ++t)
            {
                int index = (band * Frames + t) * 2;
                int sourceIndex = t * FrameWidth + 2 * band;
                packed[index] = spectrum[sourceIndex];
                packed[index + 1] = spectrum[sourceIndex + 1];
            }
            try
            {
                using var outputs = session.Run([named], [Output], runOptions);
                if (outputs.Single().AsTensor<float>() is not DenseTensor<float> dense ||
                    !dense.Dimensions.SequenceEqual(OutputShape))
                    throw new ConversionException("model_output", "O Duality retornou máscaras incompatíveis.");
                UnpackMasks(dense.Buffer.Span, maskVoice, maskBacking);
            }
            catch (OnnxRuntimeException) when (token.IsCancellationRequested)
            {
                token.ThrowIfCancellationRequested();
                throw;
            }
            stft.Synthesize(spectrum, maskVoice, voice[0], voice[1]);
            if (splitVoice) stft.Synthesize(spectrum, maskBacking, backing[0], backing[1]);

            bool last = start + Usable >= source.Frames;
            int ready = last ? (int)(source.Frames - start) : Step;
            Blend(voice, carryVoice, start > 0, last, ready, scale);
            if (splitVoice) Blend(backing, carryBacking, start > 0, last, ready, scale);
            for (int c = 0; c < 2; ++c)
            {
                source.Copy(c, start, ready, scratch);
                for (int i = 0; i < ready; ++i)
                {
                    mixture[c][i] = scratch[i] - voice[c][i];
                    if (splitVoice) voice[c][i] -= backing[c][i];
                }
            }
            writers[0].Write(voice, 0, ready);
            if (splitVoice) writers[1].Write(backing, 0, ready);
            writers[^1].Write(mixture, 0, ready);
            progress?.Report(("Separando vozes com Duality · CPU", Math.Min(source.Frames, start + ready) / (double)source.Frames));
            if (last) break;
        }
    }

    private static void UnpackMasks(ReadOnlySpan<float> raw, float[] voice, float[] back)
    {
        for (int t = 0; t < Frames; ++t)
        for (int band = 0; band < SpectrumChannels; ++band)
        {
            int i = (band * Frames + t) * 2;
            int j = t * FrameWidth + 2 * band;
            int k = voice.Length + i;
            float re = raw[i], im = raw[i + 1], bre = raw[k], bim = raw[k + 1];
            if (!float.IsFinite(re) || !float.IsFinite(im) || !float.IsFinite(bre) || !float.IsFinite(bim))
                throw new ConversionException("model_output", "O Duality retornou valores inválidos.");
            voice[j] = re;
            voice[j + 1] = im;
            back[j] = re * bre - im * bim;
            back[j + 1] = re * bim + im * bre;
        }
    }

    internal static void Blend(float[][] pcm, float[][] carry, bool hasPrior, bool last, int frames, float scale,
        int context = Context, int transition = Transition, int step = Step)
    {
        for (int c = 0; c < 2; ++c)
        {
            for (int i = 0; i < frames; ++i)
            {
                float current = pcm[c][context + i] / scale;
                pcm[c][i] = hasPrior && i < transition ? carry[c][i] + current * (i / (transition - 1f)) : current;
            }
            if (!last)
                for (int i = 0; i < transition; ++i)
                    carry[c][i] = pcm[c][context + step + i] / scale * (1 - i / (transition - 1f));
        }
    }

    internal static void ReadReflected(MappedWavSource source, long start, long[] positions, float[] scratch, float[][] pcm)
    {
        long period = Math.Max(1, 2 * (source.Frames - 1));
        long first = source.Frames - 1, last = 0;
        for (int i = 0; i < positions.Length; ++i)
        {
            long p = ((start + i) % period + period) % period;
            positions[i] = Math.Min(p, period - p);
            first = Math.Min(first, positions[i]);
            last = Math.Max(last, positions[i]);
        }
        int count = (int)(last - first + 1);
        for (int c = 0; c < 2; ++c)
        {
            source.Copy(c, first, count, scratch);
            for (int i = 0; i < positions.Length; ++i) pcm[c][i] = scratch[positions[i] - first];
        }
    }

    private static bool Matches(IReadOnlyDictionary<string, NodeMetadata> values, string name, int[] shape) =>
        values.TryGetValue(name, out var value) && value.ElementType == typeof(float) && value.Dimensions.SequenceEqual(shape);

    private static ModelFile[] LoadManifest()
    {
        using var stream = typeof(MusicRockDuality).Assembly.GetManifestResourceStream("rock-duality.json")
            ?? throw new InvalidDataException("Manifesto Duality ausente.");
        using var manifest = JsonDocument.Parse(stream);
        var m = manifest.RootElement;
        var files = m.GetProperty("files").Deserialize<ModelFile[]>(JsonSerializerOptions.Web);
        if (m.GetProperty("id").GetString() != Id || m.GetProperty("sampleRate").GetInt32() != MusicSeparation.ModelRate ||
            m.GetProperty("window").GetInt32() != Fft || m.GetProperty("hop").GetInt32() != Hop ||
            m.GetProperty("frames").GetInt32() != Frames ||
            files is not [var graph, var weights] || graph.Name != Graph || weights.Name != Graph + ".data" ||
            files.Any(file => file.Bytes <= 0 || file.Sha256.Length != 64 || !file.Sha256.All(Uri.IsHexDigit)))
            throw new InvalidDataException("Manifesto Duality incompatível.");
        return files;
    }
}
