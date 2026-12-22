using System.IO.Compression;
using System.Text.Json;
using ImageMagick;
using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Engine.Image;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

public sealed class PlayerImageTests
{
    private static string Fixture(string name)
    {
        for (var dir = new DirectoryInfo(AppContext.BaseDirectory); dir is not null; dir = dir.Parent)
        {
            var path = Path.Combine(dir.FullName, "fixtures", "player", "images", name);
            if (File.Exists(path)) return path;
        }
        throw new FileNotFoundException(name);
    }

    public static TheoryData<string, int, bool, bool> JxlCases => new()
    {
        { "rgb-10.jxl", 10, false, false },
        { "rgb-12.jxl", 12, false, false },
        { "rgb-16.jxl", 16, false, false },
        { "gray-16.jxl", 16, false, true },
        { "alpha.jxl", 16, true, false },
        { "hdr-float.jxl", 32, false, false },
    };

    [Theory]
    [MemberData(nameof(JxlCases))]
    public void Libjxl_Decodes_Depth_Alpha_Gray_And_Hdr_To_Sdr(string name, int depth, bool alpha, bool grayscale)
    {
        var preview = PlayerImageCodec.Decode(Fixture(name));
        Assert.Equal(depth, preview.Metadata.BitDepth);
        Assert.Equal(alpha, preview.Metadata.Alpha);
        Assert.Equal(grayscale, preview.Metadata.Grayscale);
        Assert.Equal(16U, preview.Metadata.Width);
        Assert.Equal(12U, preview.Metadata.Height);
        Assert.Single(preview.Frames);
        using var image = new MagickImage(preview.Frames[0].Png);
        var pixel = image.GetPixels().GetPixel(15, 0)!;
        if (name != "hdr-float.jxl")
        {
            Assert.Equal(65535, pixel.GetChannel(0));
            if (!grayscale)
            {
                Assert.Equal(0, pixel.GetChannel(1));
                Assert.InRange(pixel.GetChannel(2), 37760, 37810);
            }
        }
        if (alpha) Assert.True(pixel.GetChannel(3) < 65535);
        if (name == "hdr-float.jxl") Assert.Equal("Rec.2100 PQ", preview.Metadata.ColorSpace);
    }

    [Fact]
    public async Task Animated_Jxl_Keeps_Frame_Timing_And_Loop()
    {
        var preview = PlayerImageCodec.Decode(Fixture("animated.jxl"));
        Assert.Equal(3, preview.Metadata.FrameCount);
        Assert.Equal([80, 120, 160], preview.Frames.Select(frame => frame.DurationMs).ToArray());
        Assert.True(preview.Metadata.Animated);
        using var package = new MemoryStream();
        await PlayerImageBundle.WriteAsync(package, preview);
        package.Position = 0;
        using var zip = new ZipArchive(package, ZipArchiveMode.Read);
        Assert.Equal(4, zip.Entries.Count);
        using var manifest = JsonDocument.Parse(zip.GetEntry("manifest.json")!.Open());
        Assert.Equal("slt.player.image-preview.v1", manifest.RootElement.GetProperty("schema").GetString());
    }

    [Fact]
    public void Tiff_Avif_Psd_And_Raw_Use_Real_Decoders()
    {
        Assert.Equal(3, PlayerImageCodec.Decode(Fixture("multipage.tiff")).Metadata.FrameCount);
        Assert.True(PlayerImageCodec.Decode(Fixture("static.avif")).Frames[0].Png.Length > 8);
        var animated = PlayerImageCodec.Decode(Fixture("animated.avif"));
        Assert.Equal(3, animated.Metadata.FrameCount);
        var psd = PlayerImageCodec.Decode(Fixture("composite.psd"));
        Assert.True(psd.Metadata.EmbeddedPreview);
        Assert.Equal(16U, psd.Metadata.Width);
        var raw = PlayerImageCodec.Decode(Fixture("preview.dng"));
        Assert.True(raw.Metadata.EmbeddedPreview);
    }

    [Fact]
    public void Large_Image_Uses_Preview_Budget_And_Svg_Is_Inert()
    {
        var large = PlayerImageCodec.Decode(Fixture("large-67mp.png"));
        Assert.Equal(8192U, large.Metadata.Width);
        using var preview = new MagickImage(large.Frames[0].Png);
        Assert.True(preview.Width <= 1600 && preview.Height <= 1600);
        var sanitized = PlayerSvgSanitizer.Sanitize(File.ReadAllText(Fixture("hostile.svg")));
        Assert.DoesNotContain("script", sanitized, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("127.0.0.1", sanitized, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("example.com", sanitized, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("file:", sanitized, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("javascript:", sanitized, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("onclick", sanitized, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("foreignObject", sanitized, StringComparison.OrdinalIgnoreCase);
    }

    [Fact]
    public void Tiles_And_Visual_Effects_Are_Bounded_And_Nondestructive()
    {
        var source = PlayerImageCodec.Decode(Fixture("rgb-16.jxl")).Frames[0].Png;
        var tiles = new PlayerImageTiles();
        var tile = tiles.Get(source, 0, 0, 512, 512);
        Assert.True(tile.Length > 0);
        Assert.Throws<ArgumentOutOfRangeException>(() => tiles.Get(source, -1, 0, 512, 512));
        for (var index = 0; index < 20; index++) tiles.Get(source, 0, 0, 512, 512);
        Assert.Equal(1, typeof(PlayerImageTiles).GetField("cache", System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Instance)!.GetValue(tiles) is System.Collections.IDictionary dictionary ? dictionary.Count : -1);
        var adjusted = PlayerImageEffects.Apply(source, 1, 1, 0);
        Assert.NotEqual(source, adjusted);
        using var original = new MagickImage(source);
        using var changed = new MagickImage(adjusted);
        Assert.True(changed.GetPixels().GetPixel(15, 0)!.GetChannel(0) >= original.GetPixels().GetPixel(15, 0)!.GetChannel(0));
    }

    [Fact]
    public void Export_Copy_Preserves_Or_Removes_Metadata_Without_Touching_Source()
    {
        var source = Fixture("rgb-16.jxl");
        var directory = Directory.CreateTempSubdirectory("slt-image-export-");
        try
        {
            var before = File.ReadAllBytes(source);
            var copy = Path.Combine(directory.FullName, "copy.jxl");
            PlayerImageExporter.ExportCopy(source, copy, false);
            Assert.Equal(before, File.ReadAllBytes(copy));
            var stripped = Path.Combine(directory.FullName, "stripped.jxl");
            PlayerImageExporter.ExportCopy(source, stripped, true);
            Assert.True(new FileInfo(stripped).Length > 0);
            Assert.Equal(before, File.ReadAllBytes(source));
            Assert.Throws<IOException>(() => PlayerImageExporter.ExportCopy(source, stripped, false));
        }
        finally { directory.Delete(true); }
    }
}
