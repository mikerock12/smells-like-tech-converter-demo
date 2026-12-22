using System.Text.Json;
using SmellsLikeTech.Converter.Core.Player;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>Chave e cache da legenda automática, iguais na web e no Android.</summary>
public sealed class PlayerAsrCacheTests
{
    private static string Fixture()
    {
        for (var dir = new DirectoryInfo(AppContext.BaseDirectory); dir is not null; dir = dir.Parent)
        {
            var path = Path.Combine(dir.FullName, "fixtures", "player", "asr", "impressao.json");
            if (File.Exists(path)) return path;
        }
        throw new FileNotFoundException("fixtures/player/asr/impressao.json");
    }

    [Fact]
    public void Fingerprint_Matches_Web_And_Android()
    {
        using var json = JsonDocument.Parse(File.ReadAllText(Fixture()));
        var cases = json.RootElement.GetProperty("cases").EnumerateArray().ToList();
        Assert.Equal(4, cases.Count);
        foreach (var item in cases)
        {
            var size = item.GetProperty("size").GetInt32();
            var bytes = new byte[size];
            for (var i = 0; i < size; i++) bytes[i] = (byte)((i * 31 + 7) & 255);
            using var stream = new MemoryStream(bytes);
            Assert.Equal(item.GetProperty("key").GetString(),
                PlayerAsrCache.Fingerprint(stream, size, item.GetProperty("model").GetString()!, item.GetProperty("language").GetString()!));
        }
    }

    [Fact]
    public void Stores_Finds_And_Keeps_The_Most_Recent()
    {
        var dir = Directory.CreateTempSubdirectory("slt-asr-");
        try
        {
            var cache = new PlayerAsrCache(dir.FullName);
            var first = new string('a', 64);
            Assert.Null(cache.Find(first));
            cache.Store(first, "1\n00:00:00,000 --> 00:00:01,000\nOi\n");
            Assert.Equal("1\n00:00:00,000 --> 00:00:01,000\nOi\n", cache.Find(first));
            Assert.Throws<ArgumentException>(() => cache.Find("../fora"));
            var start = DateTime.UtcNow.AddHours(-1);
            for (var i = 0; i < PlayerAsrCache.Limit + 3; i++)
            {
                var key = i.ToString("x64");
                cache.Store(key, "x");
                File.SetLastWriteTimeUtc(Path.Combine(dir.FullName, key + ".srt"), start.AddSeconds(i));
            }
            cache.Store(new string('f', 64), "y");
            Assert.Equal(PlayerAsrCache.Limit, dir.GetFiles("*.srt").Length);
            Assert.Null(cache.Find(0.ToString("x64")));
            Assert.Equal("y", cache.Find(new string('f', 64)));
        }
        finally { dir.Delete(true); }
    }
}
