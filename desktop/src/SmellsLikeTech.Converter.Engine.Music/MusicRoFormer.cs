using Microsoft.ML.OnnxRuntime;
using Microsoft.ML.OnnxRuntime.Tensors;
using SmellsLikeTech.Converter.Core;
using SmellsLikeTech.Converter.Core.Music;

namespace SmellsLikeTech.Converter.Engine.Music;

internal static class MusicRoFormer
{
    public static string Id => RoFormerManifest.Legacy.Id;
    public static string FileName => RoFormerManifest.Legacy.FileName;
    public static long Bytes => RoFormerManifest.Legacy.Bytes;
    public static string Sha256 => RoFormerManifest.Legacy.Sha256;
    public static IReadOnlyList<MusicStemDefinition> Stems { get; } = RoFormerManifest.Legacy.Stems(false);

    public static void Separate(IMusicSource source, string model, IReadOnlyList<StreamingWavWriter> writers,
        IReadOnlyList<MusicStemDefinition> stems, RoFormerManifest manifest, int strength,
        IProgress<(string Stage, double Fraction)>? progress, CancellationToken token)
    {
        if (source.Frames <= 0) throw new ConversionException("invalid_wav", "O áudio está vazio.");
        int samples = manifest.Samples, step = samples / 2, fade = samples / 10, leaves = stems.Count - 1;
        var heads = stems.Take(leaves).Select(stem => Array.IndexOf(manifest.HeadIds, stem.Id)).ToArray();
        if (writers.Count != stems.Count || stems[^1].Id != "outros" || heads.Any(i => i < 0))
            throw new ConversionException("model_mismatch", "As faixas não conferem com o manifesto RoFormer.");
        using var stft = new MusicNative.ComplexStft((uint)manifest.Window, (uint)manifest.Hop, (uint)samples);
        using var options = new SessionOptions
        {
            GraphOptimizationLevel = GraphOptimizationLevel.ORT_ENABLE_ALL,
            IntraOpNumThreads = Math.Min(4, Core.Jobs.InferenceProcessors.InferenceThreads()),
            EnableCpuMemArena = false,
            EnableMemoryPattern = false,
        };
        using var session = new InferenceSession(model, options);
        if (!TensorMatches(session.InputMetadata, manifest.Input, manifest.InputShape) ||
            !TensorMatches(session.OutputMetadata, manifest.Output, manifest.OutputShape))
            throw new ConversionException("model_mismatch", "Os tensores do RoFormer divergem do manifesto.");
        using var runOptions = new RunOptions();
        using var cancellation = token.Register(() => runOptions.Terminate = true);
        var spectrum = new float[stft.SpectrumSize];
        var input = NamedOnnxValue.CreateFromTensor(manifest.Input, new DenseTensor<float>(spectrum, manifest.InputShape));
        float[][] pcm = [new float[samples], new float[samples]];
        float[][] original = [new float[samples], new float[samples]];
        float[][] decoded = [new float[samples], new float[samples]];
        var sums = Enumerable.Range(0, leaves).Select(_ => new[] { new float[samples], new float[samples] }).ToArray();
        var weights = new float[samples];
        var blockWeights = new float[samples];
        var positions = new long[samples];
        long margin = Math.Min(step, source.Frames - 1);
        long end = source.Frames + margin;
        for (long start = -margin; start < source.Frames; start += step)
        {
            token.ThrowIfCancellationRequested();
            int valid = (int)Math.Min(samples, end - start);
            ReadBlock(source, start, valid, positions, original, pcm);
            stft.Analyze(pcm[0], pcm[1], spectrum);
            try
            {
                using var outputs = session.Run([input], [manifest.Output], runOptions);
                var masks = outputs.Single().AsTensor<float>();
                if (masks is not DenseTensor<float> dense || !masks.Dimensions.SequenceEqual(manifest.OutputShape))
                    throw new ConversionException("model_mismatch", "O formato de saída do RoFormer não confere.");
                token.ThrowIfCancellationRequested();
                if (manifest.IsRock) stft.ReconcileRock(spectrum, dense.Buffer.Span, strength);
                for (int i = 0; i < valid; ++i)
                {
                    blockWeights[i] = Weight(i, start > -margin, start + valid < end, samples, fade);
                    weights[i] += blockWeights[i];
                }
                for (int stem = 0; stem < leaves; ++stem)
                {
                    token.ThrowIfCancellationRequested();
                    stft.Synthesize(spectrum, dense.Buffer.Span.Slice(heads[stem] * spectrum.Length, spectrum.Length),
                        decoded[0], decoded[1], manifest.ZeroDc);
                    for (int i = 0; i < valid; ++i)
                    {
                        float weight = blockWeights[i];
                        sums[stem][0][i] += decoded[0][i] * weight;
                        sums[stem][1][i] += decoded[1][i] * weight;
                    }
                }
            }
            catch (OnnxRuntimeException) when (token.IsCancellationRequested)
            {
                token.ThrowIfCancellationRequested();
                throw;
            }
            int first = (int)Math.Max(0, -start);
            int last = (int)Math.Clamp(source.Frames - start, 0, step);
            if (last > first)
            {
                token.ThrowIfCancellationRequested();
                for (int channel = 0; channel < 2; ++channel)
                {
                    for (int i = first; i < last; ++i)
                    {
                        double residual = pcm[channel][i];
                        foreach (var stem in sums)
                        {
                            stem[channel][i] /= weights[i];
                            if (!float.IsFinite(stem[channel][i]))
                                throw new ConversionException("model_output", "O RoFormer devolveu uma amostra inválida.");
                            residual -= stem[channel][i];
                        }
                        decoded[channel][i] = (float)residual;
                    }
                }
                for (int stem = 0; stem < leaves; ++stem) writers[stem].Write(sums[stem], first, last - first);
                writers[leaves].Write(decoded, first, last - first);
            }
            Shift(weights, step);
            foreach (var stem in sums)
            {
                Shift(stem[0], step);
                Shift(stem[1], step);
            }
            progress?.Report((manifest.IsRock ? "Separando com Rock Precision · CPU" : "Separando com o RoFormer",
                Math.Clamp((start + step) / (double)source.Frames, 0, 1)));
        }
    }

    private static bool TensorMatches(IReadOnlyDictionary<string, NodeMetadata> meta, string name, int[] shape) =>
        meta.TryGetValue(name, out var tensor) && tensor.ElementType == typeof(float) && tensor.Dimensions.SequenceEqual(shape);

    private static void ReadBlock(IMusicSource source, long start, int valid, long[] positions, float[][] original, float[][] pcm)
    {
        int samples = pcm[0].Length;
        long min = source.Frames - 1;
        long max = 0;
        for (int i = 0; i < valid; ++i)
        {
            long index = start + i;
            if (index < 0) index = -index;
            if (index >= source.Frames) index = 2 * (source.Frames - 1) - index;
            positions[i] = index;
            min = Math.Min(min, index);
            max = Math.Max(max, index);
        }
        for (int channel = 0; channel < 2; ++channel)
        {
            source.Copy(channel, min, (int)(max - min + 1), original[channel]);
            for (int i = 0; i < valid; ++i) pcm[channel][i] = original[channel][(int)(positions[i] - min)];
            if (valid > samples - valid)
                for (int i = valid; i < samples; ++i) pcm[channel][i] = pcm[channel][2 * (valid - 1) - i];
            else
                Array.Clear(pcm[channel], valid, samples - valid);
        }
    }

    private static float Weight(int i, bool fadeIn, bool fadeOut, int samples, int fade)
    {
        if (fadeIn && i < fade) return i / (float)(fade - 1);
        if (fadeOut && i >= samples - fade) return (samples - 1 - i) / (float)(fade - 1);
        return 1;
    }

    private static void Shift(float[] values, int step)
    {
        Array.Copy(values, step, values, 0, step);
        Array.Clear(values, step, step);
    }
}
