using Microsoft.ML.OnnxRuntime;
using Microsoft.ML.OnnxRuntime.Tensors;
using SmellsLikeTech.Converter.Core.Player;

namespace SmellsLikeTech.Converter.Engine.Music;

/// <summary>
/// Codificador e decodificador OPUS-MT do tradutor de legendas do Player. Fica neste projeto porque
/// é o que já traz o ONNX Runtime; a preparação das falas está no núcleo (<see cref="PlayerTranslation"/>).
/// O decodificador não usa cache de atenção e devolve só os logits da última posição.
/// </summary>
public sealed class PlayerTranslationOnnx : IPlayerTranslationModel
{
    private readonly PlayerTranslation.Model model;
    private readonly InferenceSession encoder;
    private readonly InferenceSession decoder;

    public PlayerTranslationOnnx(PlayerTranslation.Model model, string folder)
    {
        this.model = model;
        using var options = new SessionOptions
        {
            IntraOpNumThreads = Math.Max(1, Core.Jobs.InferenceProcessors.InferenceThreads()),
            InterOpNumThreads = 1,
            GraphOptimizationLevel = GraphOptimizationLevel.ORT_ENABLE_ALL,
        };
        encoder = new InferenceSession(Path.Combine(folder, model.Encoder.Name), options);
        try { decoder = new InferenceSession(Path.Combine(folder, model.Decoder.Name), options); }
        catch { encoder.Dispose(); throw; }
    }

    public int[] Generate(int[] ids, CancellationToken token)
    {
        var length = ids.Length;
        var input = new DenseTensor<long>(ids.Select(id => (long)id).ToArray(), [1, length]);
        var mask = new DenseTensor<long>(Enumerable.Repeat(1L, length).ToArray(), [1, length]);
        DenseTensor<float> hidden;
        using (var encoded = encoder.Run([NamedOnnxValue.CreateFromTensor("input_ids", input), NamedOnnxValue.CreateFromTensor("attention_mask", mask)]))
        {
            var state = encoded.First().AsTensor<float>();
            hidden = new DenseTensor<float>(state.ToArray(), state.Dimensions.ToArray());
        }
        var output = new List<int> { model.Start };
        for (var step = 0; step < PlayerTranslation.Limit(length); step++)
        {
            token.ThrowIfCancellationRequested();
            var previous = new DenseTensor<long>(output.Select(id => (long)id).ToArray(), [1, output.Count]);
            using var result = decoder.Run([
                NamedOnnxValue.CreateFromTensor("input_ids", previous),
                NamedOnnxValue.CreateFromTensor("encoder_hidden_states", hidden),
                NamedOnnxValue.CreateFromTensor("encoder_attention_mask", mask),
            ]);
            var logits = result.First().AsTensor<float>();
            var next = PlayerTranslation.Pick(logits is DenseTensor<float> dense ? dense.Buffer.Span : logits.ToArray(), model.Padding);
            if (next == model.End || next < 0) break;
            output.Add(next);
        }
        return [.. output.Skip(1)];
    }

    public void Dispose()
    {
        encoder.Dispose();
        decoder.Dispose();
    }
}
