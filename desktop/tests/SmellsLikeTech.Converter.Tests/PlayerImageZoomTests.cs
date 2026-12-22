using System.Text.Json;
using SmellsLikeTech.Converter.Core.Player;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>Os casos de packages/converter-core/player-zoom-casos.json saem da regra em JS.</summary>
public sealed class PlayerImageZoomTests
{
    private static JsonElement Cases()
    {
        var root = AppContext.BaseDirectory;
        while (!File.Exists(Path.Combine(root, "packages", "converter-core", "player-zoom-casos.json")))
            root = Path.GetDirectoryName(root) ?? throw new InvalidOperationException("Casos não encontrados.");
        return JsonDocument.Parse(File.ReadAllText(Path.Combine(root, "packages", "converter-core", "player-zoom-casos.json"))).RootElement.Clone();
    }

    [Fact]
    public void Matches_Shared_Cases()
    {
        var cases = Cases();
        foreach (var item in cases.GetProperty("encaixe").EnumerateArray())
        {
            var e = item.GetProperty("entrada");
            Assert.Equal(item.GetProperty("escala").GetDouble(),
                PlayerImageZoom.Fit(e[0].GetDouble(), e[1].GetDouble(), e[2].GetDouble(), e[3].GetDouble(), e[4].GetDouble(), e[5].GetBoolean()), 9);
        }
        foreach (var item in cases.GetProperty("roda").EnumerateArray())
            Assert.Equal(item.GetProperty("fator").GetDouble(), PlayerImageZoom.WheelFactor(item.GetProperty("passos").GetDouble()), 9);
        foreach (var item in cases.GetProperty("zoom").EnumerateArray())
        {
            var e = item.GetProperty("entrada");
            var (zoom, panX, panY) = PlayerImageZoom.AtPoint(e[0].GetDouble(), e[1].GetDouble(), e[2].GetDouble(), e[3].GetDouble(), e[4].GetDouble(), e[5].GetDouble());
            Assert.Equal(item.GetProperty("zoom").GetDouble(), zoom, 9);
            Assert.Equal(item.GetProperty("panX").GetDouble(), panX, 9);
            Assert.Equal(item.GetProperty("panY").GetDouble(), panY, 9);
        }
    }

    [Fact]
    public void Turned_Picture_Still_Fits()
    {
        // Retrato 3000 × 4000 girado numa tela 1920 × 1080: a altura girada (3000) limita.
        Assert.Equal(0.36, PlayerImageZoom.Fit(1920, 1080, 3000, 4000, 90), 9);
        Assert.Equal(0.27, PlayerImageZoom.Fit(1920, 1080, 3000, 4000, 0), 9);
    }
}
