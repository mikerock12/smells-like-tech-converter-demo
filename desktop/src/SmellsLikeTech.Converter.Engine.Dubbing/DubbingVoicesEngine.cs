using System.Collections;
using SherpaOnnx;
using SmellsLikeTech.Converter.Core.Dubbing;
using SmellsLikeTech.Converter.Core.Jobs;

namespace SmellsLikeTech.Converter.Engine.Dubbing;

/// <summary>As vozes prontas: Supertonic 3 em cinco idiomas e o Kokoro do próprio aplicativo em chinês.</summary>
public sealed class DubbingVoicesEngine(DubbingModels models, DubbingModel model, string language) : IDisposable
{
    private readonly OfflineTts tts = Open(models, language);

    private static OfflineTts Open(DubbingModels models, string language)
    {
        var config = new OfflineTtsConfig { MaxNumSentences = 1 };
        config.Model.NumThreads = InferenceProcessors.InferenceThreads();
        config.Model.Provider = "cpu";
        if (language == "zh")
        {
            var kokoro = Path.Combine(AppContext.BaseDirectory, "kokoro");
            config.Model.Kokoro.Model = Path.Combine(kokoro, "model.onnx");
            config.Model.Kokoro.Voices = Path.Combine(kokoro, "voices.bin");
            config.Model.Kokoro.Tokens = Path.Combine(kokoro, "tokens.txt");
            config.Model.Kokoro.DataDir = Path.Combine(kokoro, "espeak-ng-data");
            config.Model.Kokoro.Lexicon = $"{models.PathOf("kokoro_lexicon_us_en")},{models.PathOf("kokoro_lexicon_zh")}";
            config.RuleFsts = string.Join(',', models.PathOf("kokoro_phone_zh"), models.PathOf("kokoro_date_zh"), models.PathOf("kokoro_number_zh"));
        }
        else
        {
            config.Model.Supertonic.DurationPredictor = models.PathOf("supertonic_duration_predictor");
            config.Model.Supertonic.TextEncoder = models.PathOf("supertonic_text_encoder");
            config.Model.Supertonic.VectorEstimator = models.PathOf("supertonic_vector_estimator");
            config.Model.Supertonic.Vocoder = models.PathOf("supertonic_vocoder");
            config.Model.Supertonic.TtsJson = models.PathOf("supertonic_tts");
            config.Model.Supertonic.UnicodeIndexer = models.PathOf("supertonic_unicode_indexer");
            config.Model.Supertonic.VoiceStyle = models.PathOf("supertonic_voice");
        }
        return new OfflineTts(config);
    }

    public (float[] Pcm, int Rate) Speak(string text, int voice, double pace, CancellationToken token)
    {
        var generation = new OfflineTtsGenerationConfig { Sid = voice, Speed = (float)pace, NumSteps = model.Steps, Extra = new Hashtable { ["lang"] = language } };
        var audio = tts.GenerateWithConfig(text, generation, (_, _, _, _) => token.IsCancellationRequested ? 0 : 1);
        try
        {
            token.ThrowIfCancellationRequested();
            return (audio.Samples, audio.SampleRate);
        }
        finally { audio.Dispose(); }
    }

    public void Dispose() => tts.Dispose();
}

/// <summary>O identificador de vozes (CAM++): diz quais falas são da mesma pessoa.</summary>
public sealed class DubbingSpeakerModel : IDisposable
{
    private readonly SpeakerEmbeddingExtractor extractor;

    public DubbingSpeakerModel(string path)
    {
        var config = new SpeakerEmbeddingExtractorConfig { Model = path, NumThreads = InferenceProcessors.InferenceThreads(), Provider = "cpu" };
        extractor = new SpeakerEmbeddingExtractor(config);
    }

    /// <summary>Mono a 16 kHz; falas curtas demais são repetidas até meio segundo.</summary>
    public float[] Compute(float[] pcm)
    {
        if (pcm.Length < 8000)
        {
            var longer = new float[8000];
            for (var i = 0; i < longer.Length; i++) longer[i] = pcm.Length == 0 ? 0 : pcm[i % pcm.Length];
            pcm = longer;
        }
        using var stream = extractor.CreateStream();
        stream.AcceptWaveform(16_000, pcm);
        stream.InputFinished();
        return extractor.Compute(stream);
    }

    public void Dispose() => extractor.Dispose();
}
