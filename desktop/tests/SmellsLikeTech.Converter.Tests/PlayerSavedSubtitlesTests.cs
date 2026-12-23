using SmellsLikeTech.Converter.Core.Player;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

public sealed class PlayerSavedSubtitlesTests
{
    private static string Example()
    {
        for (var folder = new DirectoryInfo(AppContext.BaseDirectory); folder is not null; folder = folder.Parent)
            if (Path.Combine(folder.FullName, "fixtures", "player", "legenda-salva", "exemplo.json") is var path && File.Exists(path)) return File.ReadAllText(path).Trim();
        throw new FileNotFoundException("exemplo.json");
    }

    /// <summary>O mesmo arquivo que a web e o Android conferem.</summary>
    [Fact]
    public void Format_IsTheSameInTheThreeApps()
    {
        var text = Example();
        var tracks = PlayerSavedSubtitles.Read(text);
        Assert.Equal(new SubtitleTiming(-1_500_000, 1.001), tracks[0]!.Timing);
        Assert.Equal("Olá, ação!\nSegunda linha", tracks[0]!.Cues[0].Text);
        Assert.True(tracks[1]!.Translated);
        Assert.True(System.Text.Json.Nodes.JsonNode.DeepEquals(System.Text.Json.Nodes.JsonNode.Parse(text), System.Text.Json.Nodes.JsonNode.Parse(PlayerSavedSubtitles.Write(tracks))));
        Assert.Throws<InvalidDataException>(() => PlayerSavedSubtitles.Write([null, null]));
        foreach (var bad in new[] { text.Replace(".v1", ".v9"), text.Replace("\"escala\":1.001", "\"escala\":0"), text.Replace("\"trilha\":1", "\"trilha\":2"), text.Replace("\"fim\":2500000", "\"fim\":1") })
            Assert.Throws<InvalidDataException>(() => PlayerSavedSubtitles.Read(bad));
    }

    [Fact]
    public void Saved_FollowsTheVideo_NotItsName()
    {
        var folder = Directory.CreateTempSubdirectory("slt-legenda-salva-").FullName;
        try
        {
            var (video, moved, other) = (Path.Combine(folder, "aula.mp4"), Path.Combine(folder, "outro nome.mp4"), Path.Combine(folder, "b.mp4"));
            File.WriteAllBytes(video, [.. Enumerable.Range(0, 5000).Select(i => (byte)i)]);
            File.WriteAllBytes(other, [1, 2, 3]);
            var store = new PlayerSavedSubtitles(Path.Combine(folder, "salvas"));
            Assert.Null(store.Find(video));
            store.Save(video, PlayerSavedSubtitles.Read(Example()));
            File.Move(video, moved);
            Assert.Equal(new SubtitleTiming(-1_500_000, 1.001), store.Find(moved)![0]!.Timing);
            Assert.Null(store.Find(other));
            store.Forget(moved);
            Assert.Null(store.Find(moved));
        }
        finally { Directory.Delete(folder, true); }
    }
}
