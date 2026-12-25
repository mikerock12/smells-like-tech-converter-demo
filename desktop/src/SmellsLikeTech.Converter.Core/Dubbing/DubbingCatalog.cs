using System.Text.Json;
using System.Text.Json.Serialization;

namespace SmellsLikeTech.Converter.Core.Dubbing;

public sealed record DubbingFile(
    [property: JsonPropertyName("nome")] string Name,
    [property: JsonPropertyName("bytes")] long Bytes,
    [property: JsonPropertyName("sha256")] string Sha256,
    [property: JsonPropertyName("url")] string? Url,
    [property: JsonPropertyName("origem")] string? Origin = null);

public sealed record DubbingLanguage([property: JsonPropertyName("id")] string Id, [property: JsonPropertyName("rotulo")] string Label);

public sealed record DubbingVoices(
    [property: JsonPropertyName("arquivos")] IReadOnlyList<string> Files,
    [property: JsonPropertyName("femininas")] IReadOnlyList<int> Female,
    [property: JsonPropertyName("masculinas")] IReadOnlyList<int> Male);

public sealed record DubbingModel(
    [property: JsonPropertyName("id")] string Id,
    [property: JsonPropertyName("rotulo")] string Label,
    [property: JsonPropertyName("resumo")] string Summary,
    [property: JsonPropertyName("tecnico")] string Technical,
    [property: JsonPropertyName("clona")] bool Clones,
    [property: JsonPropertyName("arquivos")] IReadOnlyList<string>? Files,
    [property: JsonPropertyName("vozes")] IReadOnlyDictionary<string, DubbingVoices>? Voices,
    [property: JsonPropertyName("referencia")] string? Reference,
    [property: JsonPropertyName("passos")] int Steps,
    [property: JsonPropertyName("memoriaMb")] int MemoryMb,
    [property: JsonPropertyName("memoriaDeVideoMb")] int VideoMemoryMb,
    [property: JsonPropertyName("locais")] IReadOnlyList<string> Places,
    [property: JsonPropertyName("idiomas")] IReadOnlyList<string>? Languages = null)
{
    /// <summary>Imitar a voz não funciona em todo idioma: o catálogo só libera os que passaram na medição.</summary>
    public bool Speaks(string language) => Languages is null || Languages.Contains(language);

    /// <summary>As vozes prontas do idioma: o chinês usa o Kokoro, os outros o Supertonic.</summary>
    public DubbingVoices? VoicesFor(string language) =>
        Voices is null ? null : Voices.TryGetValue(language, out var own) ? own : Voices["padrao"];
}

/// <summary>
/// Os modelos da dublagem, com tamanho, SHA-256 e o que cada um exige. O mesmo arquivo
/// (<c>packages/converter-core/dublagem/dublagem-modelos.json</c>) serve ao site e ao Android.
/// </summary>
public sealed record DubbingCatalog(
    [property: JsonPropertyName("endereco")] string BaseUrl,
    [property: JsonPropertyName("idiomas")] IReadOnlyList<DubbingLanguage> Languages,
    [property: JsonPropertyName("arquivos")] IReadOnlyDictionary<string, DubbingFile> Files,
    [property: JsonPropertyName("comuns")] IReadOnlyDictionary<string, IReadOnlyList<string>> Shared,
    [property: JsonPropertyName("ritmo")] JsonElement Pace,
    [property: JsonPropertyName("modelos")] IReadOnlyList<DubbingModel> Models)
{
    private static readonly Lazy<DubbingCatalog> Loaded = new(() =>
    {
        using var stream = typeof(DubbingCatalog).Assembly.GetManifestResourceStream("dublagem-modelos.json")
            ?? throw new InvalidOperationException("Catálogo da dublagem ausente.");
        return JsonSerializer.Deserialize<DubbingCatalog>(stream)!;
    });

    public static DubbingCatalog Default => Loaded.Value;

    public DubbingModel? Model(string id) => Models.FirstOrDefault(m => m.Id == id);

    public string UrlOf(DubbingFile file) => file.Url ?? BaseUrl + file.Name;

    /// <summary>
    /// O que precisa estar neste computador. Com <paramref name="remote"/>, a tradução e as vozes
    /// imitadas ficam na máquina do cliente; só o que roda aqui é baixado.
    /// </summary>
    public IReadOnlyList<DubbingFile> Required(DubbingModel model, string language, bool remote)
    {
        List<string> keys = [.. Shared["personagens"]];
        if (!remote) keys.AddRange(Shared["traducao"]);
        if (model.VoicesFor(language) is { } voices) keys.AddRange(voices.Files);
        else if (!remote) keys.AddRange([.. model.Files ?? [], .. Shared["escuta"]]);
        return [.. keys.Select(k => Files[k])];
    }

    /// <summary>Segundos por segundo de som (ou por fala, na tradução) medidos num PC de 4 núcleos ou numa T4.</summary>
    public double PaceOf(string stage, bool remote)
    {
        var table = remote ? Pace.GetProperty("remoto") : Pace;
        return table.TryGetProperty(stage, out var value) ? value.GetDouble() : 1;
    }
}
