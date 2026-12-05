using System.Security.Cryptography;
using System.Text.Json;
using Microsoft.ML.OnnxRuntime;
using Microsoft.ML.OnnxRuntime.Tensors;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Music;

namespace SmellsLikeTech.Converter.Engine.Music;

internal static class MusicRockDuet
{
    public const string Id = "drypaint-dueto-t801";
    private const int Fft = 2048, Hop = 441, Width = (Fft + 2) * 2;
    internal sealed record Model(string Id, string File, long Bytes, string Hash, int Frames, int Heads, int Context, int Transition, string Variable)
    {
        private string Folder => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "SmellsLikeTechConverter", "Modelos", "musica");
        public string InstallPath => Path.Combine(Folder, File);
        public string PathToModel => Environment.GetEnvironmentVariable(Variable) ??
            (System.IO.File.Exists(InstallPath) ? InstallPath : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "SLTRockPrecisionStudio", "Modelos", File));
        public bool IsInstalled => MusicNative.HasComplexStft && new FileInfo(PathToModel) is { Exists: true } file && file.Length == Bytes;
    }
    internal static readonly Model Duet = Read("dueto", "SLT_MUSIC_DRYPAINT_ONNX");
    internal static readonly Model Guitar = Read("guitarra", "SLT_MUSIC_DRYPAINT_GUITAR_ONNX");
    public static bool IsInstalled => Duet.IsInstalled;

    private static Model Read(string key, string variable)
    {
        using var stream = typeof(MusicRockDuet).Assembly.GetManifestResourceStream("roformer-especialistas-local.json")!;
        using var document = JsonDocument.Parse(stream);
        var settings = document.RootElement.GetProperty(key);
        return new Model(settings.GetProperty("id").GetString()!, settings.GetProperty("file").GetString()!,
            settings.GetProperty("bytes").GetInt64(), settings.GetProperty("sha256").GetString()!,
            settings.GetProperty("frames").GetInt32(), settings.GetProperty("heads").GetInt32(),
            settings.GetProperty("context").GetInt32(), settings.GetProperty("transition").GetInt32(), variable);
    }

    public static void Separate(string vocals, string guide, string leadPath, string backingPath, CancellationToken token,
        IProgress<(string Stage, double Fraction)>? progress) =>
        Separate(Duet, vocals, guide, leadPath, backingPath, token, progress);

    internal static void SeparateGuitar(string input, string basePath, string soloPath, CancellationToken token,
        IProgress<(string Stage, double Fraction)>? progress) =>
        Separate(Guitar, input, null, soloPath, basePath, token, progress);

    private static void Separate(Model settings, string inputPath, string? guide, string leadPath, string backingPath,
        CancellationToken token, IProgress<(string Stage, double Fraction)>? progress)
    {
        int block = (settings.Frames - 1) * Hop, context = settings.Context * Hop, transition = settings.Transition * Hop;
        int usable = block - 2 * context, step = usable - transition;
        int[] inputShape = [1, settings.Frames, Width], outputShape = [settings.Heads, settings.Frames, Width];
        string model = settings.PathToModel;
        using var graph = File.OpenRead(model);
        if (graph.Length != settings.Bytes || Convert.ToHexStringLower(SHA256.HashData(graph)) != settings.Hash)
            throw new ConversionException("model_mismatch", "O arquivo local do Dry Paint não corresponde à versão validada.");
        token.ThrowIfCancellationRequested();
        using var options = new SessionOptions
        {
            IntraOpNumThreads = Math.Min(2, Core.Jobs.InferenceProcessors.InferenceThreads()),
            InterOpNumThreads = 1,
            EnableCpuMemArena = false,
            EnableMemoryPattern = false,
        };
        using var session = new InferenceSession(model, options);
        using var runOptions = new RunOptions();
        using var registration = token.Register(() => runOptions.Terminate = true);
        using var parent = new MappedWavSource(inputPath);
        using var reference = guide is null ? null : new MappedWavSource(guide);
        if (parent.Frames <= 0 || reference is not null && reference.Frames != parent.Frames)
            throw new ConversionException("invalid_wav", "As faixas do Dry Paint têm duração incompatível.");
        using var leadWriter = new StreamingWavWriter(leadPath, 2, MusicSeparation.ModelRate);
        using var backingWriter = new StreamingWavWriter(backingPath, 2, MusicSeparation.ModelRate);
        using var stft = new MusicNative.ComplexStft(Fft, Hop, (uint)block);
        var spectrum = new float[settings.Frames * Width];
        var mask = new float[spectrum.Length];
        var input = NamedOnnxValue.CreateFromTensor("espectro", new DenseTensor<float>(spectrum, inputShape));
        var positions = new long[block];
        var scratch = new float[block];
        float[][] mixture = [new float[block], new float[block]];
        float[][] hint = [new float[block], new float[block]];
        float[][] first = [new float[block], new float[block]];
        float[][] second = [new float[block], new float[block]];
        float[][] carry = [new float[transition], new float[transition]];
        for (long start = 0; start < parent.Frames; start += step)
        {
            token.ThrowIfCancellationRequested();
            MusicRockDuality.ReadReflected(parent, start - context, positions, scratch, mixture);
            if (reference is not null) MusicRockDuality.ReadReflected(reference, start - context, positions, scratch, hint);
            stft.Analyze(mixture[0], mixture[1], spectrum);
            try
            {
                using var outputs = session.Run([input], ["mascaras"], runOptions);
                if (outputs.Single().AsTensor<float>() is not DenseTensor<float> dense ||
                    !dense.Dimensions.SequenceEqual(outputShape))
                    throw new ConversionException("model_output", "O Dry Paint retornou máscaras incompatíveis.");
                var values = dense.Buffer.Span;
                CopyMask(values[..mask.Length], mask);
                stft.Synthesize(spectrum, mask, first[0], first[1]);
                if (reference is not null)
                {
                    CopyMask(values[mask.Length..], mask);
                    stft.Synthesize(spectrum, mask, second[0], second[1]);
                }
            }
            catch (OnnxRuntimeException) when (token.IsCancellationRequested)
            {
                token.ThrowIfCancellationRequested();
                throw;
            }

            float[][] primary = reference is null || MatchGuide(first, second, hint) >= 0 ? first : second;
            float[][] other = ReferenceEquals(primary, first) ? second : first;
            if (reference is not null)
                for (int c = 0; c < 2; ++c)
                    for (int i = 0; i < block; ++i)
                        primary[c][i] += .5f * (mixture[c][i] - primary[c][i] - other[c][i]);
            bool last = start + usable >= parent.Frames;
            int ready = last ? (int)(parent.Frames - start) : step;
            MusicRockDuality.Blend(primary, carry, start > 0, last, ready, 1, context, transition, step);
            for (int c = 0; c < 2; ++c)
                for (int i = 0; i < ready; ++i)
                    other[c][i] = mixture[c][context + i] - primary[c][i];
            leadWriter.Write(primary, 0, ready);
            backingWriter.Write(other, 0, ready);
            progress?.Report((reference is null ? "Separando guitarra base e solo com Dry Paint" : "Separando as duas vozes com Dry Paint", (start + ready) / (double)parent.Frames));
            if (last) break;
        }
    }

    private static void CopyMask(ReadOnlySpan<float> source, Span<float> target)
    {
        for (int i = 0; i < source.Length; ++i)
            if (!float.IsFinite(source[i]))
                throw new ConversionException("model_output", "O dueto retornou valores inválidos.");
        source.CopyTo(target);
        // O checkpoint original zera a componente DC nos dois canais.
        for (int frame = 0; frame < source.Length / Width; ++frame) target.Slice(frame * Width, 4).Clear();
    }

    private static double MatchGuide(float[][] first, float[][] second, float[][] hint)
    {
        double score = 0;
        for (int c = 0; c < 2; ++c)
            for (int i = 0; i < hint[c].Length; ++i)
                score += (first[c][i] - second[c][i]) * hint[c][i];
        return score;
    }
}
