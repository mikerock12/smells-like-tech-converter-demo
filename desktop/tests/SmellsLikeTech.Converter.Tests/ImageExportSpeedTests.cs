using System.Diagnostics;
using SkiaSharp;
using SmellsLikeTech.Converter.Engine.Image;
using Xunit;
using Xunit.Abstractions;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>
/// A exportação de uma foto grande com círculo e fundo desfocado (relato de 16/12/2026: a
/// exportação parada por mais de 10 minutos). A gaussiana exata do fundo custava (6σ + 1) contas
/// por pixel; o desfoque em três caixas custa o mesmo para qualquer σ.
/// </summary>
public sealed class ImageExportSpeedTests(ITestOutputHelper saida)
{
    [Fact]
    public void FotoGrandeComFundoDesfocadoRenderizaEmSegundos()
    {
        using var foto = new ImageMagick.MagickImage("gradient:#1e78c8-#f0a020", 4000, 3000);
        var projeto = ImageProject.FromPhoto("Foto", foto.ToByteArray(ImageMagick.MagickFormat.Png));
        var doc = ImageComposition.CropEllipse(projeto.Document, new CropArea(500, 0, 3500, 3000), projeto.PhotoSize).Doc;
        doc = ImageComposition.Fit(doc, 4000, 2250, projeto.PhotoSize);
        doc = ImageComposition.PhotoBackground(doc, "desfocada", 0.6, projeto.PhotoSize, "teste");
        projeto.Apply(doc);
        saida.WriteLine($"desfoque do fundo: {doc.Layers[0].Ajustes.Desfoque}");

        var relogio = Stopwatch.StartNew();
        using var imagem = projeto.Compose();
        saida.WriteLine($"composição de {imagem.Width} × {imagem.Height}: {relogio.ElapsedMilliseconds} ms");
        Assert.Equal(4000, imagem.Width);
        Assert.Equal(2250, imagem.Height);
        Assert.True(relogio.Elapsed < TimeSpan.FromSeconds(60), $"{relogio.Elapsed}");
        // Nos cantos, fora do círculo, o fundo cobre a tela inteira.
        Assert.Equal(255, imagem.GetPixel(2, 2).Alpha);
        Assert.Equal(255, imagem.GetPixel(3997, 2247).Alpha);
    }

    [Fact]
    public void DesfoqueEmCaixasNaoDependeDoRaio()
    {
        var canal = new double[2000 * 1000];
        for (var i = 0; i < canal.Length; i++) canal[i] = i % 2000 / 2000.0;
        var relogio = Stopwatch.StartNew();
        ImageAdjustments.Blur(canal, 2000, 1000, 5);
        var pequeno = relogio.Elapsed;
        relogio.Restart();
        ImageAdjustments.Blur(canal, 2000, 1000, 50);
        var grande = relogio.Elapsed;
        saida.WriteLine($"σ 5: {pequeno.TotalMilliseconds} ms; σ 50: {grande.TotalMilliseconds} ms");
        Assert.True(grande < pequeno * 4 + TimeSpan.FromMilliseconds(200), $"σ 50 levou {grande}, σ 5 levou {pequeno}");
    }

    [Fact]
    public void AmpliadorEmParaleloDaOMesmoResultado()
    {
        // Os pesos são da SLTI e ficam fora do Git: o teste só roda onde a bancada os tem.
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        while (dir is not null && !File.Exists(Path.Combine(dir.FullName, "laboratorio", "imagem", "modelos", "ampliador-2x.json"))) dir = dir.Parent;
        if (dir is null) return;
        var pesos = File.ReadAllBytes(Path.Combine(dir.FullName, "laboratorio", "imagem", "modelos", "ampliador-2x.json"));
        using var entrada = new SKBitmap(53, 37, SKColorType.Rgba8888, SKAlphaType.Unpremul);
        for (var y = 0; y < 37; y++)
            for (var x = 0; x < 53; x++)
                entrada.SetPixel(x, y, new SKColor((byte)(x * 37 % 256), (byte)(y * 43 % 256), (byte)((x + y) * 11 % 256), (byte)(x == 0 ? 0 : 255)));
        using var paralelo = new SltiUpscaler(pesos).Apply(entrada);
        var kernels = System.Text.Json.JsonDocument.Parse(pesos).RootElement.GetProperty("kernels")
            .EnumerateArray().Select(k => k.EnumerateArray().Select(v => v.GetDouble()).ToArray()).ToArray();
        var fonte = entrada.Pixels;
        static byte C(double v) => (byte)Math.Clamp(Math.Round(v), 0, 255);
        for (var y = 0; y < 37; y++)
            for (var x = 0; x < 53; x++)
                for (var fase = 0; fase < 4; fase++)
                {
                    double r = 0, g = 0, b = 0, a = 0;
                    var k = 0;
                    for (var dy = -2; dy <= 2; dy++)
                        for (var dx = -2; dx <= 2; dx++)
                        {
                            var cor = fonte[Math.Clamp(y + dy, 0, 36) * 53 + Math.Clamp(x + dx, 0, 52)];
                            var peso = kernels[fase][k++] * cor.Alpha;
                            a += peso; r += peso * cor.Red; g += peso * cor.Green; b += peso * cor.Blue;
                        }
                    var alfa = C(a);
                    var esperado = alfa == 0 ? new SKColor(0, 0, 0, 0) : new SKColor(C(r / a), C(g / a), C(b / a), alfa);
                    Assert.Equal(esperado, paralelo.GetPixel(2 * x + fase % 2, 2 * y + fase / 2));
                }
    }
}
