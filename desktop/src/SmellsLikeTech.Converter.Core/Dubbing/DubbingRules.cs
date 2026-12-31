using System.Buffers.Binary;
using System.Runtime.InteropServices;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Serialization;
using SmellsLikeTech.Converter.Core.Player;

namespace SmellsLikeTech.Converter.Core.Dubbing;

public sealed record DubbingLine(
    [property: JsonPropertyName("inicio")] double Start,
    [property: JsonPropertyName("fim")] double End,
    [property: JsonPropertyName("texto")] string Text)
{
    [JsonIgnore] public double Seconds => End - Start;

    /// <summary>Os trechos entre as pausas da voz original, cada um com as suas palavras.</summary>
    [JsonPropertyName("partes"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public IReadOnlyList<DubbingLine>? Parts { get; init; }

    /// <summary>Início e fim da frase a que esta parte pertence.</summary>
    [JsonPropertyName("frase"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public double[]? Phrase { get; init; }

    /// <summary>Trechos da pessoa que servem de amostra para imitar a voz, um por tentativa.</summary>
    [JsonPropertyName("amostras"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public double[][]? Samples { get; init; }

    /// <summary>Um trecho longo da pessoa com as palavras que diz: imita melhor o timbre nos modelos que aceitam os dois.</summary>
    [JsonPropertyName("citacao"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public DubbingLine? Quote { get; init; }

    [JsonIgnore] public double PhraseStart => Phrase?[0] ?? Start;
    [JsonIgnore] public double PhraseEnd => Phrase?[1] ?? End;
    /// <summary>Segundos com voz, sem as pausas.</summary>
    [JsonIgnore] public double Voiced => Parts is { Count: > 0 } parts ? parts.Sum(p => p.Seconds) : Seconds;
}

/// <summary>As frases traduzidas abertas em partes: uma tomada para cada trecho da voz original.</summary>
public sealed record DubbingParts(
    [property: JsonPropertyName("falas")] IReadOnlyList<DubbingLine> Lines,
    [property: JsonPropertyName("textos")] IReadOnlyList<string> Texts,
    [property: JsonPropertyName("volumes")] IReadOnlyList<float> Levels,
    [property: JsonPropertyName("elenco")] DubbingCast Cast,
    [property: JsonPropertyName("legendas")] IReadOnlyList<DubbingLine> Subtitles);

public sealed record DubbingTone([property: JsonPropertyName("f0")] float Pitch, [property: JsonPropertyName("rms")] float Rms, [property: JsonPropertyName("sonoro")] float Voiced);

public sealed record DubbingPerson(
    [property: JsonPropertyName("f0")] float Pitch,
    [property: JsonPropertyName("feminina")] bool Female,
    [property: JsonPropertyName("voz")] int? Voice,
    [property: JsonPropertyName("segundos")] float Seconds,
    [property: JsonPropertyName("referencia")] IReadOnlyList<int> Reference);

public sealed record DubbingCast([property: JsonPropertyName("falas")] IReadOnlyList<int> Lines, [property: JsonPropertyName("pessoas")] IReadOnlyList<DubbingPerson> People);

public sealed record DubbingText([property: JsonPropertyName("texto")] string Text, [property: JsonPropertyName("previsto")] double Expected, [property: JsonPropertyName("longa")] bool TooLong);

/// <param name="Choice">Fica a tomada de maior valor: entre as claras, a mais parecida com a pessoa.</param>
public sealed record DubbingCheck([property: JsonPropertyName("nota")] double Score, [property: JsonPropertyName("clara")] bool Clear, [property: JsonPropertyName("escolha")] double Choice);

/// <param name="Ratio">Duração natural da tomada sobre a da voz original.</param>
/// <param name="Pace">Ritmo a pedir a uma voz que aceita ritmo; 1 quando a tomada já está perto.</param>
public sealed record DubbingTake([property: JsonPropertyName("velocidade")] double Speed, [property: JsonPropertyName("segundos")] double Seconds, [property: JsonPropertyName("refazer")] bool Retry,
    [property: JsonPropertyName("razao")] double Ratio, [property: JsonPropertyName("ritmo")] double Pace);

/// <summary>
/// As regras da dublagem no núcleo Rust (<c>native/slt-player/src/dubbing.rs</c>), iguais nos três
/// aplicativos: quais falas dublar, quem fala, como a tomada cabe no tempo e a mistura final.
/// </summary>
public static class DubbingRules
{
    private const uint PitchOp = 32, SpeakersOp = 33, PromptOp = 34, ReplyOp = 35, FitOp = 36, MixOp = 37, EnvelopeOp = 38, CheckOp = 40, PhrasesOp = 41, PartsOp = 42, VoiceOp = 43;
    private static readonly JsonSerializerOptions Json = new() { Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    /// <summary>Volume a cada 20 ms (mono, 16 kHz, blocos de minutos inteiros).</summary>
    public static float[] Envelope(ReadOnlySpan<float> pcm) => MemoryMarshal.Cast<byte, float>(Call(EnvelopeOp, MemoryMarshal.AsBytes(pcm).ToArray(), []).AsSpan(1)).ToArray();

    /// <summary>
    /// Leva o texto reconhecido ao instante em que a voz separada realmente soa: uma fala por frase, com as partes entre as pausas.
    /// <paramref name="slack"/> é o quanto, em segundos, os tempos recebidos podem estar errados.
    /// </summary>
    public static IReadOnlyList<DubbingLine> Phrases(ReadOnlySpan<float> envelope, IEnumerable<DubbingLine> cues, double slack, bool keep) =>
        Read<List<DubbingLine>>(PhrasesOp, MemoryMarshal.AsBytes(envelope).ToArray(), Bytes(new { falas = cues, folga = slack, manter = keep }));

    /// <summary>Abre as frases traduzidas nas partes que as vozes vão dizer.</summary>
    public static DubbingParts Parts(IReadOnlyList<DubbingLine> lines, IEnumerable<string?> texts, IReadOnlyList<float> levels, DubbingCast cast) =>
        Read<DubbingParts>(PartsOp, Bytes(new { falas = lines, textos = texts, volumes = levels, elenco = cast }), []);

    /// <summary>Altura e volume de uma fala (mono, 16 kHz).</summary>
    public static DubbingTone Pitch(ReadOnlySpan<float> pcm) => Read<DubbingTone>(PitchOp, MemoryMarshal.AsBytes(pcm).ToArray(), []);

    public static DubbingCast Speakers(IReadOnlyList<float[]> embeddings, IReadOnlyList<(double Seconds, float Pitch)> lines, int people, DubbingVoices? voices)
    {
        var dimension = embeddings[0].Length;
        var data = new float[embeddings.Count * dimension];
        for (var i = 0; i < embeddings.Count; i++) embeddings[i].CopyTo(data, i * dimension);
        return Read<DubbingCast>(SpeakersOp, MemoryMarshal.AsBytes(data.AsSpan()).ToArray(), Bytes(new
        {
            dimensao = dimension,
            falas = lines.Select(l => new { segundos = l.Seconds, f0 = l.Pitch }),
            pessoas = people,
            femininas = voices?.Female ?? [],
            masculinas = voices?.Male ?? [],
        }));
    }

    public static string Prompt(string language, DubbingLine line, string tooLong = "")
    {
        using var body = JsonDocument.Parse(Call(PromptOp, Bytes(new { idioma = language, texto = line.Text, segundos = line.Voiced, longa = tooLong, partes = line.Parts ?? [] }), []).AsMemory(1));
        return body.RootElement.GetProperty("pedido").GetString()!;
    }

    /// <summary>A tradução limpa. Com várias partes, as palavras de cada uma vêm separadas por " | ".</summary>
    public static DubbingText Reply(string language, string answer, DubbingLine line) =>
        Read<DubbingText>(ReplyOp, Bytes(new { idioma = language, resposta = answer, original = line.Text, segundos = line.Voiced, partes = line.Parts ?? [] }), []);

    /// <summary>Quanto da fala se entende na tomada, comparando o texto com o que o reconhecedor ouviu.</summary>
    /// <param name="likeness">O quanto a voz da tomada parece a da pessoa (<see cref="Likeness"/>).</param>
    /// <param name="attempt">Quantas tomadas a fala já teve antes desta.</param>
    public static DubbingCheck Check(string text, string heard, double ratio = 0, string idioma = "", double? likeness = null, int attempt = 0) =>
        Read<DubbingCheck>(CheckOp, Bytes(new { texto = text, ouvido = heard, razao = ratio, idioma, semelhanca = likeness, tentativa = attempt }), []);

    /// <summary>Leva um som mono aos 16 kHz que o modelo de quem fala escuta.</summary>
    public static float[] Voice(ReadOnlySpan<float> pcm, int rate) => MemoryMarshal.Cast<byte, float>(Call(VoiceOp, MemoryMarshal.AsBytes(pcm).ToArray(), Bytes(new { taxa = rate })).AsSpan(1)).ToArray();

    /// <summary>Cosseno entre duas vozes: 1 é a mesma, perto de 0 são pessoas diferentes.</summary>
    public static double Likeness(float[] a, float[] b)
    {
        double dot = 0, x = 0, y = 0;
        for (var i = 0; i < Math.Min(a.Length, b.Length); i++) { dot += a[i] * b[i]; x += a[i] * a[i]; y += b[i] * b[i]; }
        return x > 0 && y > 0 ? dot / Math.Sqrt(x * y) : 0;
    }

    /// <summary>Apara, ajusta a duração e o volume e leva a tomada à taxa final.</summary>
    public static (DubbingTake Take, float[] Pcm) Fit(ReadOnlySpan<float> pcm, int rate, int output, string language, string text, double target, double maximum, float rms, float f0 = 0)
    {
        // Uma voz imitada pode não parar de falar. O excesso nunca caberia na fala, e o núcleo recusa áudio longo demais.
        if (pcm.Length > 30 * rate) pcm = pcm[..(30 * rate)];
        var result = Call(FitOp, MemoryMarshal.AsBytes(pcm).ToArray(),
            Bytes(new { taxa = rate, saida = output, idioma = language, texto = text, alvo = target, maximo = maximum, rms, f0 }));
        var length = checked((int)BinaryPrimitives.ReadUInt32LittleEndian(result.AsSpan(1)));
        return (JsonSerializer.Deserialize<DubbingTake>(result.AsSpan(5, length), Json)!, MemoryMarshal.Cast<byte, float>(result.AsSpan(5 + length)).ToArray());
    }

    /// <summary>
    /// As falas que nenhuma voz conseguiu dizer e as frases que ficaram sem tradução: nelas a voz original permanece.
    /// Uma parte sem palavras não conta quando as outras partes da mesma frase já dizem a tradução.
    /// </summary>
    public static IReadOnlyList<int> Unspoken(IReadOnlyList<DubbingLine> lines, IReadOnlyList<string?> texts, IReadOnlyList<double> takes)
    {
        var all = Enumerable.Range(0, lines.Count);
        var said = all.Where(i => !string.IsNullOrWhiteSpace(texts[i])).Select(i => (lines[i].PhraseStart, lines[i].PhraseEnd)).ToHashSet();
        return [.. all.Where(i => takes[i] <= 0 && (!string.IsNullOrWhiteSpace(texts[i]) || !said.Contains((lines[i].PhraseStart, lines[i].PhraseEnd))))];
    }

    /// <summary>Um bloco final: fundo e voz originais (estéreo intercalado) e as tomadas (mono). A voz original só volta em <paramref name="originals"/>.</summary>
    public static float[] Mix(ReadOnlySpan<float> backgroundVoiceTakes, int rate, long start, IEnumerable<DubbingLine> originals, double background) =>
        MemoryMarshal.Cast<byte, float>(Call(MixOp, MemoryMarshal.AsBytes(backgroundVoiceTakes).ToArray(),
            Bytes(new { taxa = rate, inicio = start, originais = originals.Select(l => new[] { l.Start, l.End }), fundo = background })).AsSpan(1)).ToArray();

    private static byte[] Bytes(object value) => JsonSerializer.SerializeToUtf8Bytes(value, Json);

    private static T Read<T>(uint op, byte[] data, byte[] arg) => JsonSerializer.Deserialize<T>(Call(op, data, arg).AsSpan(1), Json)!;

    private static byte[] Call(uint op, byte[] data, byte[] arg)
    {
        var output = PlayerTextTools.RunBytes(op, data, arg);
        if (output[0] != PlayerTextTools.Ok) throw new InvalidDataException("O núcleo da dublagem recusou estes dados.");
        return output;
    }
}
