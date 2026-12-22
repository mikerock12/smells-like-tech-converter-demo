using System.Text.Json;
using SmellsLikeTech.Converter.Engine.Image;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>
/// Recorte em forma, tamanho, fundo da foto e arco-íris: o mesmo resultado do site e do Android.
/// imagem-composicao-casos.json (node scripts/imagem-composicao-casos.mjs) traz o esperado em JS.
/// </summary>
public sealed class ImageCompositionTests
{
    private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);
    private static JsonElement Casos()
    {
        using var doc = JsonDocument.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "imagem-composicao-casos.json")));
        return doc.RootElement.Clone();
    }

    private static CropArea Area(JsonElement o) =>
        new(o.GetProperty("esquerda").GetDouble(), o.GetProperty("topo").GetDouble(), o.GetProperty("direita").GetDouble(), o.GetProperty("base").GetDouble());

    /// <summary>Confere só as chaves do JSON do site: o C# grava campos padrão a mais (cor, tamanho…) que o site omite.</summary>
    private static void Same(string where, JsonElement expected, JsonElement actual)
    {
        if (expected.ValueKind == JsonValueKind.Null) { Assert.True(actual.ValueKind is JsonValueKind.Null or JsonValueKind.Undefined, where); return; }
        switch (expected.ValueKind)
        {
            case JsonValueKind.Number:
                Assert.True(Math.Abs(expected.GetDouble() - actual.GetDouble()) < 1e-6, $"{where}: {expected} ≠ {actual}");
                break;
            case JsonValueKind.Object:
                foreach (var p in expected.EnumerateObject())
                    Same($"{where}.{p.Name}", p.Value, actual.TryGetProperty(p.Name, out var v) ? v : default);
                break;
            case JsonValueKind.Array:
                Assert.Equal(expected.GetArrayLength(), actual.GetArrayLength());
                for (var i = 0; i < expected.GetArrayLength(); i++) Same($"{where}[{i}]", expected[i], actual[i]);
                break;
            default:
                Assert.Equal(expected.ToString(), actual.ToString());
                break;
        }
    }

    private static JsonElement Json(ImageDocument doc) => JsonDocument.Parse(ImageProject.ToJson(doc)).RootElement.Clone();

    [Fact]
    public void MesmosResultadosDoSiteEDoAndroid()
    {
        var casos = Casos();
        var fotos = casos.GetProperty("tamanhoDasFotos");
        ImageComposition.PhotoSize size = a => a is not null && fotos.TryGetProperty(a, out var t) ? (t[0].GetInt32(), t[1].GetInt32()) : null;
        var inputs = new Dictionary<string, ImageDocument> { ["base"] = ImageProject.ParseDocument(casos.GetProperty("base").GetRawText()) };
        foreach (var o in casos.GetProperty("operacoes").EnumerateArray())
        {
            var input = inputs[o.GetProperty("entrada").GetString()!];
            int? skipped = null;
            ImageDocument doc;
            switch (o.GetProperty("op").GetString())
            {
                case "recortarRetangulo": doc = ImageComposition.CropRectangle(input, Area(o.GetProperty("area")), size); break;
                case "recortarElipse": (doc, var s1) = ImageComposition.CropEllipse(input, Area(o.GetProperty("area")), size); skipped = s1; break;
                case "recortarLivre":
                    var outline = o.GetProperty("contorno").EnumerateArray().Select(p => new[] { p[0].GetDouble(), p[1].GetDouble() }).ToArray();
                    (doc, var s2) = ImageComposition.CropFree(input, outline, size); skipped = s2; break;
                case "enquadrar": doc = ImageComposition.Fit(input, o.GetProperty("largura").GetInt32(), o.GetProperty("altura").GetInt32(), size); break;
                default:
                    doc = ImageComposition.PhotoBackground(input, o.GetProperty("efeito").GetString()!, o.GetProperty("intensidade").GetDouble(), size, o.GetProperty("id").GetString()!);
                    break;
            }
            var name = o.GetProperty("nome").GetString()!;
            Same(name, o.GetProperty("esperado"), Json(doc));
            if (o.TryGetProperty("puladas", out var p)) Assert.Equal(p.GetInt32(), skipped);
            inputs[name] = doc;
        }
        foreach (var e in casos.GetProperty("efeitos").EnumerateArray())
        {
            var a = ImageComposition.EffectAdjustments(e.GetProperty("efeito").GetString()!, e.GetProperty("intensidade").GetDouble(), e.GetProperty("ladoMaior").GetInt32());
            Same(e.GetProperty("efeito").GetString()!, e.GetProperty("ajustes"), JsonDocument.Parse(JsonSerializer.Serialize(a, Web)).RootElement);
        }
        foreach (var p in casos.GetProperty("proporcoes").EnumerateArray())
        {
            var (w, h) = ImageComposition.SizeForRatio(p.GetProperty("largura").GetInt32(), p.GetProperty("altura").GetInt32(), p.GetProperty("razao").GetDouble());
            Assert.Equal(p.GetProperty("esperado")[0].GetInt32(), w);
            Assert.Equal(p.GetProperty("esperado")[1].GetInt32(), h);
        }
        foreach (var c in casos.GetProperty("arcoIris").EnumerateArray())
            Assert.Equal(c.GetProperty("cor").GetString(), ImageComposition.RainbowColor(c.GetProperty("matiz").GetDouble(), c.GetProperty("luz").GetDouble()));
        foreach (var c in casos.GetProperty("inversos").EnumerateArray())
        {
            var (hue, light) = ImageComposition.HueAndLight(c.GetProperty("cor").GetString()!);
            Assert.Equal(c.GetProperty("matizELuz")[0].GetDouble(), hue, 9);
            Assert.Equal(c.GetProperty("matizELuz")[1].GetDouble(), light, 9);
        }
    }

    [Fact]
    public void QuadroDeRecorteSegueAProporcao()
    {
        var a = ImageComposition.LockedArea(400, 300, 1);
        Assert.Equal(270, a.Largura, 9);
        Assert.Equal(270, a.Altura, 9);
        var b = ImageComposition.DragHandle(a, "se", 20, 5, 400, 300, 1);
        Assert.Equal(b.Largura, b.Altura, 9);
        Assert.Equal(a, ImageComposition.DragHandle(a, "se", 500, 500, 400, 300, 1));
        var c = ImageComposition.DragHandle(a, "mover", -1000, 0, 400, 300, null);
        Assert.Equal(0, c.Esquerda);
        Assert.Equal(a.Largura, c.Largura, 9);
        Assert.Equal(a.Esquerda + 10, ImageComposition.Nudge(a, 0, 10, 400, 300).Esquerda, 9);
    }
}
