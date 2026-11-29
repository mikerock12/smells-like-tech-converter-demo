using System.Text.Json;
using SmellsLikeTech.Converter.Engine.Image;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>
/// A matemática de pixel do editor de imagem é a mesma do site e do Android: imagem-casos.json
/// (gerado por node scripts/imagem-casos.mjs) traz o esperado calculado em JS.
/// </summary>
public sealed class ImageAdjustmentsTests
{
    private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);
    private static JsonElement Casos()
    {
        using var doc = JsonDocument.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "imagem-casos.json")));
        return doc.RootElement.Clone();
    }

    [Fact]
    public void CoresBatemComOJs()
    {
        foreach (var caso in Casos().GetProperty("cor").EnumerateArray())
        {
            var a = caso.GetProperty("ajustes").Deserialize<ImageAdjust>(Web)!;
            foreach (var c in caso.GetProperty("cores").EnumerateArray())
            {
                var e = c.GetProperty("entrada").EnumerateArray().Select(x => x.GetDouble()).ToArray();
                var s = c.GetProperty("saida").EnumerateArray().Select(x => x.GetDouble()).ToArray();
                var (r, g, b) = ImageAdjustments.AdjustColor(e[0], e[1], e[2], a);
                Assert.True(Math.Abs(r - s[0]) < 1e-9 && Math.Abs(g - s[1]) < 1e-9 && Math.Abs(b - s[2]) < 1e-9,
                    $"{caso.GetProperty("ajustes")} {string.Join(",", e)}: {r},{g},{b} contra {string.Join(",", s)}");
            }
        }
    }

    [Fact]
    public void ImagensBatemComOJs()
    {
        var casos = Casos();
        var w = casos.GetProperty("largura").GetInt32();
        var h = casos.GetProperty("altura").GetInt32();
        var semente = casos.GetProperty("semente").GetUInt32();
        var baseImg = casos.GetProperty("base").EnumerateArray().Select(x => (byte)x.GetInt32()).ToArray();
        foreach (var caso in casos.GetProperty("imagens").EnumerateArray())
        {
            var a = caso.GetProperty("ajustes").Deserialize<ImageAdjust>(Web)!;
            var pixels = (byte[])baseImg.Clone();
            ImageAdjustments.Apply(pixels, w, h, a, semente);
            Assert.Equal(caso.GetProperty("saida").EnumerateArray().Select(x => (byte)x.GetInt32()).ToArray(), pixels);
        }
    }

    [Fact]
    public void MascarasRuidoSementesEPerspectivaBatemComOJs()
    {
        var casos = Casos();
        foreach (var caso in casos.GetProperty("mascaras").EnumerateArray())
        {
            var m = caso.GetProperty("mascara").Deserialize<ImageMask>(Web)!;
            foreach (var p in caso.GetProperty("pontos").EnumerateArray())
                Assert.True(Math.Abs(ImageAdjustments.GradientCoverage(m, p.GetProperty("x").GetDouble(), p.GetProperty("y").GetDouble()) - p.GetProperty("v").GetDouble()) < 1e-9);
        }
        foreach (var r in casos.GetProperty("ruido").EnumerateArray())
            Assert.Equal(r.GetProperty("v").GetDouble(), ImageAdjustments.Noise(r.GetProperty("x").GetInt32(), r.GetProperty("y").GetInt32(), (uint)r.GetProperty("semente").GetDouble()));
        foreach (var s in casos.GetProperty("sementes").EnumerateArray())
            Assert.Equal(s.GetProperty("semente").GetUInt32(), ImageAdjustments.SeedOf(s.GetProperty("id").GetString()!));
        var p8 = casos.GetProperty("perspectiva");
        var desloc = p8.GetProperty("deslocamentos").EnumerateArray().Select(x => x.GetDouble()).ToArray();
        var cantos = ImageAdjustments.PerspectiveCorners(p8.GetProperty("largura").GetDouble(), p8.GetProperty("altura").GetDouble(), desloc);
        var matriz = ImageAdjustments.Homography(p8.GetProperty("largura").GetDouble(), p8.GetProperty("altura").GetDouble(), cantos);
        var esperada = p8.GetProperty("matriz").EnumerateArray().Select(x => x.GetDouble()).ToArray();
        for (var i = 0; i < 9; i++) Assert.True(Math.Abs(matriz[i] - esperada[i]) < 1e-9, $"matriz[{i}]");
    }

    [Fact]
    public void ProjetoV2ComFormaMascaraEMisturaRenderizaESalva()
    {
        using var png = new ImageMagick.MagickImage(ImageMagick.MagickColor.FromRgba(30, 120, 200, 255), 64, 48);
        var projeto = ImageProject.FromPhoto("Foto", png.ToByteArray(ImageMagick.MagickFormat.Png));
        var foto = projeto.Document.Layers[0] with { Ajustes = new ImageAdjust { Exposicao = 0.5, Vinheta = 0.4 } };
        var forma = new ImageLayer("forma", "Caixa")
        {
            X = 8, Y = 8, Mistura = "multiply",
            Forma = new ImageShape("retangulo", 20, 16) { Preenchimento = "#ff0000" },
            Mascara = new ImageMask("radial", false) { Cx = 18, Cy = 16, Rx = 12, Ry = 10, Suavidade = 0.5 },
        };
        var texto = new ImageLayer("texto", "Título") { Texto = "Oi", X = 30, Y = 4, Tamanho = 14, Contorno = new ImageStroke("#000000", 1) };
        projeto.Apply(projeto.Document with { Layers = [foto, forma, texto] });
        using var composicao = projeto.Compose();
        Assert.Equal(64, composicao.Width);
        // Multiplicar vermelho sobre azul escurece: o centro da caixa fica mais escuro que a foto.
        var centro = composicao.GetPixel(18, 16);
        var fora = composicao.GetPixel(60, 44);
        Assert.True(centro.Blue < fora.Blue, $"centro {centro} fora {fora}");
        using var saida = new MemoryStream();
        projeto.Save(saida);
        saida.Position = 0;
        var reaberto = ImageProject.Open(saida);
        Assert.Equal(3, reaberto.Document.Layers.Length);
        Assert.Equal("multiply", reaberto.Document.Layers[1].Mistura);
        Assert.Equal(0.5, reaberto.Document.Layers[0].Ajustes.Exposicao);
        Assert.Equal("radial", reaberto.Document.Layers[1].Mascara!.Tipo);
        Assert.NotEmpty(reaberto.Render(ImageMagick.MagickFormat.Jxl));
    }

    [Fact]
    public void RemoverObjetoPreencheAAreaPintadaNaFotoPeloNucleo()
    {
        // Como os outros testes nativos: só exige o núcleo quando a DLL foi copiada (-p:SltNativeDll=...).
        if (!File.Exists(Path.Combine(AppContext.BaseDirectory, "slt_native.dll"))) return;
        Assert.True(SmellsLikeTech.Converter.Core.Music.MusicNative.HasInpaint, "núcleo nativo 1.6 ausente");
        using var png = new ImageMagick.MagickImage(ImageMagick.MagickColor.FromRgba(30, 120, 200, 255), 64, 48);
        png.Draw(new ImageMagick.Drawing.Drawables().FillColor(ImageMagick.MagickColor.FromRgba(230, 20, 20, 255)).Rectangle(26, 18, 37, 29));
        var projeto = ImageProject.FromPhoto("Foto", png.ToByteArray(ImageMagick.MagickFormat.Png));
        // A foto deslocada e ampliada: a pincelada (pixels do documento) precisa voltar pela matriz da camada.
        var foto = projeto.Document.Layers[0] with { X = 4, Y = 2, Escala = 1.5 };
        projeto.Apply(projeto.Document with { Layers = [foto] });
        var antes = foto.Asset;
        using (var c = projeto.Compose()) Assert.True(c.GetPixel(4 + (int)(32 * 1.5), 2 + (int)(24 * 1.5)).Red > 200);
        var traco = new ImageBrushStroke([[4 + 26 * 1.5, 2 + 23 * 1.5], [4 + 38 * 1.5, 2 + 23 * 1.5]], 12, 1, false);
        projeto.RemoveObject(foto.Id, [traco]);
        Assert.NotEqual(antes, projeto.Document.Layers[0].Asset);
        using var depois = projeto.Compose();
        var centro = depois.GetPixel(4 + (int)(32 * 1.5), 2 + (int)(24 * 1.5));
        Assert.True(centro.Red < 80 && centro.Blue > 150, $"centro {centro}");
        Assert.Throws<InvalidDataException>(() => projeto.RemoveObject(foto.Id, [new ImageBrushStroke([[5000, 5000]], 4, 1, false)]));
        using var saida = new MemoryStream();
        projeto.Save(saida);
        saida.Position = 0;
        Assert.Equal(projeto.Document.Layers[0].Asset, ImageProject.Open(saida).Document.Layers[0].Asset);
    }

    [Fact]
    public void TrocarAFotoGuardaAOriginalOcultaAbaixo()
    {
        using var png = new ImageMagick.MagickImage(ImageMagick.MagickColor.FromRgba(10, 200, 60, 255), 8, 6);
        var projeto = ImageProject.FromPhoto("Foto", png.ToByteArray(ImageMagick.MagickFormat.Png));
        var foto = projeto.Document.Layers[0];
        var (rgba, w, h) = projeto.PhotoPixels(foto.Id);
        Assert.Equal((8, 6, 200), (w, h, (int)rgba[1]));
        for (var i = 3; i < rgba.Length; i += 4) rgba[i] = 0; // o "recorte" deixa tudo transparente
        projeto.ReplacePhoto(foto.Id, rgba, w, h, keepOriginalBelow: true);
        Assert.Equal(2, projeto.Document.Layers.Length);
        var original = projeto.Document.Layers[0];
        Assert.False(original.Visivel);
        Assert.Equal(foto.Asset, original.Asset);
        Assert.Equal(foto.Id, projeto.Document.Layers[1].Id);
        Assert.NotEqual(foto.Asset, projeto.Document.Layers[1].Asset);
        using var c = projeto.Compose();
        Assert.Equal(0, c.GetPixel(4, 3).Alpha);
    }
}
