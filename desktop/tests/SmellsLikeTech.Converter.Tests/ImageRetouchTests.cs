using System.Text.Json;
using System.Text.Json.Nodes;
using SmellsLikeTech.Converter.Engine.Image;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>Retoques e maquiagem: as camadas do Windows são as mesmas do JS (imagem-retoques-casos.json).</summary>
public sealed class ImageRetouchTests
{
    private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web)
    {
        DefaultIgnoreCondition = System.Text.Json.Serialization.JsonIgnoreCondition.WhenWritingNull,
    };

    private static JsonNode Casos() => JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "imagem-retoques-casos.json")))!;

    /// <summary>Compara pelo mesmo serializador: o esperado do JS vira ImageLayer e volta a JSON.</summary>
    private static void Igual(JsonNode esperado, ImageLayer obtido, string onde)
    {
        var e = JsonSerializer.Serialize(esperado.Deserialize<ImageLayer>(Web), Web);
        var o = JsonSerializer.Serialize(obtido, Web);
        Assert.True(e == o, $"{onde}\nesperado {e}\nobtido   {o}");
    }

    [Fact]
    public void RetoquesEMaquiagensIguaisAoJs()
    {
        var casos = Casos();
        var canvas = casos["canvas"].Deserialize<ImageFrame>(Web)!;
        var foto = casos["foto"].Deserialize<ImageLayer>(Web)!;
        Assert.Equal(casos["retoques"]!.AsArray().Count, ImageRetouch.Retouches.Count);
        foreach (var r in casos["retoques"]!.AsArray())
        {
            var id = r!["id"]!.GetValue<string>();
            Igual(r["camada"]!, ImageRetouch.LayerFor(id, foto, canvas, $"r-{id}"), id);
        }
        foreach (var m in casos["maquiagens"]!.AsArray())
        {
            var id = m!["id"]!.GetValue<string>();
            var esperadas = m["camadas"]!.AsArray();
            var obtidas = ImageRetouch.MakeupLayers(id, foto, canvas, Enumerable.Range(0, esperadas.Count).Select(i => $"m-{id}-{i}").ToArray());
            Assert.Equal(esperadas.Count, obtidas.Length);
            for (var i = 0; i < obtidas.Length; i++) Igual(esperadas[i]!, obtidas[i], $"{id}[{i}]");
        }
    }

    [Fact]
    public void ProjetoAceitaAsCamadasEOPincelInvertido()
    {
        using var png = new ImageMagick.MagickImage(ImageMagick.MagickColor.FromRgba(200, 150, 120, 255), 40, 30);
        var projeto = ImageProject.FromPhoto("Retrato", png.ToByteArray(ImageMagick.MagickFormat.Png));
        var foto = projeto.Document.Layers[0];
        var batom = ImageRetouch.LayerFor("batom", foto, projeto.Document.Canvas, Guid.NewGuid().ToString());
        projeto.Apply(projeto.Document with { Layers = [foto, batom] });
        using (var c = projeto.Compose()) Assert.Equal(200, c.GetPixel(20, 15).Red); // escondida até pintar
        var traco = new ImageBrushStroke([[20, 15]], 6, 1, ImageRetouch.EraseOnMask(false, true));
        projeto.Apply(projeto.Document with { Layers = [foto, batom with { Mascara = batom.Mascara! with { Tracos = [traco] } }] });
        using (var c = projeto.Compose()) Assert.NotEqual(200, c.GetPixel(20, 15).Red);
        Assert.Throws<ArgumentException>(() => ImageRetouch.LayerFor("nada", foto, projeto.Document.Canvas, "x"));
    }
}
