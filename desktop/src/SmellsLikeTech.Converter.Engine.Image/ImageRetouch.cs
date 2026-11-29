using System.Text.Json;
using System.Text.Json.Nodes;

namespace SmellsLikeTech.Converter.Engine.Image;

/// <summary>
/// Retoques de retrato e maquiagem sem IA generativa: espelho de imagem-retoques.mjs. O catálogo
/// (imagem-retoques.json, gerado do JS) vai embutido; cada retoque vira uma camada nova sobre a
/// foto, com máscara de pincel que começa escondida. Conferido por imagem-retoques-casos.json.
/// </summary>
public static class ImageRetouch
{
    public sealed record Retouch(string Id, string Rotulo, string Grupo, string Origem, string Mistura, double Opacidade, JsonObject? Ajustes, string? Cor, string Dica);
    public sealed record MakeupItem(string Id, string? Cor, double? Opacidade);
    public sealed record Makeup(string Id, string Rotulo, MakeupItem[] Itens);

    private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);
    private static readonly HashSet<string> Multiplied = ["contraste", "saturacao", "gama"];
    private static readonly Dictionary<string, (double Min, double Max)> Limits = new()
    {
        ["exposicao"] = (-4, 4), ["brilho"] = (-1, 1), ["contraste"] = (0, 4), ["saturacao"] = (0, 4), ["vibrance"] = (-1, 1),
        ["temperatura"] = (-1, 1), ["matiz"] = (-1, 1), ["realces"] = (-1, 1), ["sombras"] = (-1, 1), ["brancos"] = (-1, 1),
        ["pretos"] = (-1, 1), ["gama"] = (0.1, 10), ["vinheta"] = (-1, 1), ["granulacao"] = (0, 1), ["nitidez"] = (0, 2), ["desfoque"] = (0, 100),
    };

    private static readonly Lazy<(Retouch[] Retouches, Makeup[] Makeups)> Catalog = new(() =>
    {
        using var stream = typeof(ImageRetouch).Assembly.GetManifestResourceStream("imagem-retoques.json")
            ?? throw new InvalidOperationException("Catálogo de retoques ausente.");
        var root = JsonNode.Parse(stream)!.AsObject();
        return (root["retoques"]!.Deserialize<Retouch[]>(Web)!, root["maquiagens"]!.Deserialize<Makeup[]>(Web)!);
    });

    public static IReadOnlyList<Retouch> Retouches => Catalog.Value.Retouches;
    public static IReadOnlyList<Makeup> Makeups => Catalog.Value.Makeups;

    /// <summary>Os ajustes da foto com os do retoque: contraste, saturação e gama se multiplicam, o resto soma.</summary>
    public static ImageAdjust Combine(ImageAdjust fromPhoto, JsonObject? fromRetouch)
    {
        var node = JsonSerializer.SerializeToNode(fromPhoto, Web)!.AsObject();
        foreach (var (key, value) in fromRetouch ?? [])
        {
            if (key is "hsl" or "curvas") { node[key] = value?.DeepClone(); continue; }
            var (min, max) = Limits[key];
            var v = value!.GetValue<double>();
            var current = node[key]!.GetValue<double>();
            var r = Multiplied.Contains(key) ? current * v : current + v;
            node[key] = Math.Round(Math.Clamp(r, min, max) * 1e6, MidpointRounding.AwayFromZero) / 1e6;
        }
        return node.Deserialize<ImageAdjust>(Web)!;
    }

    private static ImageMask HiddenBrush() => new("pincel", true) { Tracos = [] };

    /// <summary>A camada nova do retoque sobre a foto <paramref name="photo"/>, escondida até a pessoa pintar.</summary>
    public static ImageLayer LayerFor(string id, ImageLayer photo, ImageFrame canvas, string newId, string? color = null, double? opacity = null)
    {
        var r = Retouches.FirstOrDefault(x => x.Id == id) ?? throw new ArgumentException($"Retoque desconhecido: {id}.");
        if (photo.Tipo != "foto") throw new ArgumentException("Os retoques partem de uma camada de foto.");
        if (r.Origem == "copia")
            return photo with
            {
                Id = newId, Nome = r.Rotulo, Visivel = true, Bloqueada = false, Opacidade = opacity ?? r.Opacidade, Mistura = r.Mistura,
                Recorte = false, Ajustes = Combine(photo.Ajustes, r.Ajustes), Mascara = HiddenBrush(),
                Perspectiva = photo.Perspectiva?.ToArray(),
            };
        return new ImageLayer("forma", r.Rotulo)
        {
            Id = newId, Opacidade = opacity ?? r.Opacidade, Mistura = r.Mistura, Mascara = HiddenBrush(),
            Forma = new ImageShape("retangulo", canvas.Width, canvas.Height) { Preenchimento = color ?? r.Cor },
        };
    }

    /// <summary>As camadas de um conjunto de maquiagem, de baixo para cima.</summary>
    public static ImageLayer[] MakeupLayers(string setId, ImageLayer photo, ImageFrame canvas, IReadOnlyList<string> newIds)
    {
        var set = Makeups.FirstOrDefault(m => m.Id == setId) ?? throw new ArgumentException($"Maquiagem desconhecida: {setId}.");
        return set.Itens.Select((item, i) =>
        {
            var c = LayerFor(item.Id, photo, canvas, newIds[i], item.Cor, item.Opacidade);
            return c with { Nome = $"{set.Rotulo}: {c.Nome}" };
        }).ToArray();
    }

    /// <summary>O pincel numa máscara invertida pinta ao contrário: a pincelada que esconde ou revela o efeito.</summary>
    public static bool EraseOnMask(bool hide, bool inverted) => hide != inverted;
}
