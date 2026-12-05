using System.Text.Json;
using SmellsLikeTech.Converter.Core.Music;

namespace SmellsLikeTech.Converter.Engine.Music;

internal sealed class RoFormerManifest
{
    internal static readonly RoFormerManifest Legacy = Load("roformer-legado.json", false);
    internal static readonly RoFormerManifest Rock = Load("roformer-rock-precision.json", true);

    public required bool IsRock { get; init; }
    public required string Id { get; init; }
    public required string FileName { get; init; }
    public required long Bytes { get; init; }
    public required string Sha256 { get; init; }
    public required int Window { get; init; }
    public required int Hop { get; init; }
    public required int Samples { get; init; }
    public required bool ZeroDc { get; init; }
    public required string Input { get; init; }
    public required string Output { get; init; }
    public required int[] InputShape { get; init; }
    public required int[] OutputShape { get; init; }
    public required string[] HeadIds { get; init; }

    public IReadOnlyList<MusicStemDefinition> Stems(bool splitVoice) => IsRock
        ? [.. (splitVoice ? new[] { Stem("voz_principal", "Voz principal"), Stem("backing_vocal", "Backing vocal") } : [Stem("vozes", "Voz")]),
            Stem("guitarra", "Guitarra"), Stem("baixo", "Baixo"), Stem("bateria", "Bateria"), Stem("piano", "Piano"), Stem("outros", "Outros (resíduo)")]
        : [Stem("vozes", "Voz"), Stem("bateria", "Bateria"), Stem("baixo", "Baixo"),
            Stem("guitarra", "Guitarra"), Stem("piano", "Piano"), Stem("outros", "Outros (resíduo)")];

    private static MusicStemDefinition Stem(string id, string label) => new(id, label, [id]);

    private static RoFormerManifest Load(string resource, bool rock)
    {
        using var stream = typeof(RoFormerManifest).Assembly.GetManifestResourceStream(resource)
            ?? throw new InvalidDataException($"Manifesto RoFormer ausente: {resource}");
        using var document = JsonDocument.Parse(stream);
        var m = document.RootElement;
        var s = m.GetProperty("stft");
        var v = m.GetProperty("variants").GetProperty("windows");
        var license = m.GetProperty("license");
        var heads = m.GetProperty("heads").EnumerateArray().ToArray();
        var input = m.GetProperty("input");
        var output = m.GetProperty("output");
        var result = new RoFormerManifest
        {
            IsRock = rock, Id = Text(v, "id"), FileName = Text(v, "file"), Bytes = v.GetProperty("bytes").GetInt64(),
            Sha256 = Text(v, "sha256"), Window = s.GetProperty("fft").GetInt32(), Hop = s.GetProperty("hop").GetInt32(),
            Samples = s.GetProperty("windowSamples").GetInt32(), ZeroDc = s.GetProperty("zeroDc").GetBoolean(),
            Input = Text(input, "name"), Output = Text(output, "name"), InputShape = Shape(input), OutputShape = Shape(output),
            HeadIds = heads.Select(h => Text(h, "id")).ToArray(),
        };
        var canonical = new[] { "vozes", "bateria", "baixo", "guitarra", "piano", "voz_principal", "backing_vocal" };
        var upstream = new[] { "vocal", "drums", "bass", "guitar", "piano", "lead-vocal", "back-vocal" };
        var required = rock ? 7 : 5;
        if (m.GetProperty("schemaVersion").GetInt32() != 1 || Text(m, "profile") != (rock ? "rock-precision-v1" : "6") ||
            Text(m, "architecture") != "bs-roformer" || m.GetProperty("sampleRate").GetInt32() != 44100 ||
            m.GetProperty("channels").GetInt32() != 2 || Text(m, "dtype") != "float32" || Text(v, "precision") != "fp32" ||
            Text(license, "code") != "MIT" || Text(license, "weights") != "MIT" ||
            Text(license, "evidence") != "https://github.com/ZFTurbo/Music-Source-Separation-Training/issues/245" ||
            !IsHash(result.Sha256) || !IsHash(Text(m, "sourceCheckpointSha256")) || !IsHash(Text(m, "sourceConfigSha256")) ||
            result.Bytes is <= 0 or >= 1_073_741_824 || !SafeName(result.Id) || result.FileName != result.Id + ".onnx" &&
                (rock || result.FileName != "mega53-espectral-fp32-5s.onnx") ||
            result.Window != 2048 || result.Hop != 512 || result.Samples is < 44100 or > 882000 || (result.Samples & 1) != 0 ||
            s.GetProperty("overlap").GetDouble() != 0.5 || !s.GetProperty("center").GetBoolean() ||
            s.GetProperty("normalized").GetBoolean() || !result.ZeroDc || Text(s, "padding") != "reflect" ||
            Text(s, "layout") != "bin-channel-complex" || Text(s, "window") != "hann-periodic" ||
            result.Input != "espectro" || result.Output != "mascaras" || heads.Length < required || heads.Length > (rock ? 11 : 5) ||
            !result.InputShape.SequenceEqual([1, result.Samples / result.Hop + 1, 4100]) ||
            !result.OutputShape.SequenceEqual([1, heads.Length, result.InputShape[1], result.InputShape[2]]) ||
            result.HeadIds.Distinct(StringComparer.Ordinal).Count() != heads.Length)
            throw new InvalidDataException($"Manifesto RoFormer incompatível: {resource}");
        for (int i = 0; i < heads.Length; i++)
        {
            var h = heads[i];
            var id = result.HeadIds[i];
            var role = i < 5 ? "parent" : i < 7 ? "voice-evidence" : "drum-evidence";
            if (h.GetProperty("index").GetInt32() != i || Text(h, "role") != role ||
                (i < required ? id != canonical[i] || Text(h, "upstream") != upstream[i] :
                    id is not ("kick" or "snare" or "hh" or "toms") || Text(h, "upstream") != id))
                throw new InvalidDataException($"Cabeça RoFormer incompatível: {resource}");
        }
        return result;
    }

    private static bool IsHash(string s) => s.Length == 64 && s.All(c => c is >= '0' and <= '9' or >= 'a' and <= 'f');
    private static bool SafeName(string s) => s.Length is > 0 and <= 80 && s.All(c => char.IsAsciiLetterOrDigit(c) || c == '-');
    private static string Text(JsonElement e, string key) => e.GetProperty(key).GetString() ?? "";
    private static int[] Shape(JsonElement e) => e.GetProperty("shape").EnumerateArray().Select(n => n.GetInt32()).ToArray();
}
