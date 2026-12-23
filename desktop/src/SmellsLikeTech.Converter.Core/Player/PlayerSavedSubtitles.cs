using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace SmellsLikeTech.Converter.Core.Player;

/// <summary>Uma trilha salva: falas, sincronia e se veio da tradução local.</summary>
public sealed record SavedSubtitle(string Name, IReadOnlyList<SubtitleCue> Cues, SubtitleTiming Timing, bool Translated);

/// <summary>
/// Legendas que a pessoa salvou para um vídeo: as duas trilhas, com as falas editadas e o ajuste de
/// sincronia. O arquivo é achado pela impressão digital, então a legenda volta mesmo se o vídeo mudar
/// de pasta ou de nome. Mesmo formato nos três apps (<c>fixtures/player/legenda-salva/exemplo.json</c>).
/// Diferente do cache da transcrição, nada aqui é apagado sozinho.
/// </summary>
public sealed class PlayerSavedSubtitles(string directory)
{
    private const string Format = "slt.player-legendas.v1";
    private const int MaxCues = 12_000;
    private static readonly JsonSerializerOptions Json = new() { Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    private sealed record Line([property: JsonPropertyName("inicio")] long Start, [property: JsonPropertyName("fim")] long End, [property: JsonPropertyName("texto")] string Text);
    private sealed record Item([property: JsonPropertyName("trilha")] int Slot, [property: JsonPropertyName("nome")] string Name,
        [property: JsonPropertyName("atrasoUs")] long OffsetUs, [property: JsonPropertyName("escala")] double Scale,
        [property: JsonPropertyName("traduzida")] bool Translated, [property: JsonPropertyName("falas")] List<Line> Lines);
    private sealed record Body([property: JsonPropertyName("formato")] string Format, [property: JsonPropertyName("trilhas")] List<Item> Items);

    public static string Write(IReadOnlyList<SavedSubtitle?> tracks)
    {
        var items = tracks.Select((track, slot) => (track, slot)).Where(t => t.track is { Cues.Count: > 0 })
            .Select(t => new Item(t.slot, t.track!.Name, t.track.Timing.OffsetUs, t.track.Timing.Scale, t.track.Translated,
                [.. t.track.Cues.Select(cue => new Line(cue.Start, cue.End, cue.Text))])).ToList();
        if (items.Count == 0) throw new InvalidDataException("Abra ou gere uma legenda antes de salvar.");
        return JsonSerializer.Serialize(new Body(Format, items), Json);
    }

    public static SavedSubtitle?[] Read(string text)
    {
        var body = JsonSerializer.Deserialize<Body>(text, Json);
        if (body is not { Format: Format, Items: not null }) throw Unknown();
        var tracks = new SavedSubtitle?[2];
        foreach (var item in body.Items)
        {
            if (item is not { Slot: 0 or 1, Name: not null, Lines.Count: > 0 and <= MaxCues } || !double.IsFinite(item.Scale) || item.Scale <= 0
                || item.Lines.Any(line => line is null || line.Start < 0 || line.End <= line.Start || line.Text is null)) throw Unknown();
            tracks[item.Slot] = new(item.Name, [.. item.Lines.Select(line => new SubtitleCue(line.Start, line.End, line.Text))],
                new SubtitleTiming(item.OffsetUs, item.Scale), item.Translated);
        }
        return tracks;

        static InvalidDataException Unknown() => new("Legenda salva em formato desconhecido.");
    }

    private string PathFor(string video) => Path.Combine(directory, PlayerAsrCache.Fingerprint(video, "legenda-salva", "v1") + ".json");

    /// <summary>A legenda salva para este vídeo, ou null. Sem nada salvo, nem lê o vídeo.</summary>
    public SavedSubtitle?[]? Find(string video)
    {
        if (!Directory.Exists(directory) || !Directory.EnumerateFiles(directory, "*.json").Any()) return null;
        var path = PathFor(video);
        return File.Exists(path) ? Read(File.ReadAllText(path, Encoding.UTF8)) : null;
    }

    public void Save(string video, IReadOnlyList<SavedSubtitle?> tracks)
    {
        var text = Write(tracks);
        Directory.CreateDirectory(directory);
        var path = PathFor(video);
        var temporary = path + ".parcial";
        File.WriteAllText(temporary, text, new UTF8Encoding(false));
        File.Move(temporary, path, overwrite: true);
    }

    public void Forget(string video) => File.Delete(PathFor(video));
}
