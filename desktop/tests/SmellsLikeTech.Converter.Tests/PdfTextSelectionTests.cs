using System.Text.Json;
using SmellsLikeTech.Converter.Core.Player;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>Os casos de packages/converter-core/pdf-selecao-casos.json saem da regra em JS.</summary>
public sealed class PdfTextSelectionTests
{
    private static JsonElement Cases()
    {
        var root = AppContext.BaseDirectory;
        while (!File.Exists(Path.Combine(root, "packages", "converter-core", "pdf-selecao-casos.json")))
            root = Path.GetDirectoryName(root) ?? throw new InvalidOperationException("Casos não encontrados.");
        return JsonDocument.Parse(File.ReadAllText(Path.Combine(root, "packages", "converter-core", "pdf-selecao-casos.json"))).RootElement.GetProperty("casos");
    }

    [Fact]
    public void Matches_Shared_Cases()
    {
        var checkedCount = 0;
        foreach (var page in Cases().EnumerateArray())
        {
            var glyphs = page.GetProperty("glifos").EnumerateArray()
                .Select(g => new PdfGlyph(g.GetProperty("t").GetString()!, g.GetProperty("x").GetDouble(), g.GetProperty("y").GetDouble(),
                    g.GetProperty("w").GetDouble(), g.GetProperty("h").GetDouble()))
                .ToList();
            foreach (var query in page.GetProperty("consultas").EnumerateArray())
            {
                var index = PdfTextSelection.GlyphAt(glyphs, query.GetProperty("x").GetDouble(), query.GetProperty("y").GetDouble());
                Assert.Equal(query.GetProperty("glifo").GetInt32(), index);
                var word = query.GetProperty("palavra");
                Assert.Equal((word[0].GetInt32(), word[1].GetInt32()), PdfTextSelection.WordAt(glyphs, index));
                checkedCount++;
            }
            foreach (var range in page.GetProperty("intervalos").EnumerateArray())
            {
                var (a, b) = (range.GetProperty("inicio").GetInt32(), range.GetProperty("fim").GetInt32());
                Assert.Equal(range.GetProperty("texto").GetString(), PdfTextSelection.Text(glyphs, a, b));
                var expected = range.GetProperty("retangulos").EnumerateArray().ToList();
                var boxes = PdfTextSelection.Boxes(glyphs, a, b);
                Assert.Equal(expected.Count, boxes.Count);
                for (var i = 0; i < boxes.Count; i++)
                {
                    Assert.Equal(expected[i].GetProperty("x").GetDouble(), boxes[i].X, 9);
                    Assert.Equal(expected[i].GetProperty("y").GetDouble(), boxes[i].Y, 9);
                    Assert.Equal(expected[i].GetProperty("w").GetDouble(), boxes[i].W, 9);
                    Assert.Equal(expected[i].GetProperty("h").GetDouble(), boxes[i].H, 9);
                }
                checkedCount++;
            }
        }
        Assert.Equal(36, checkedCount);
    }
}
