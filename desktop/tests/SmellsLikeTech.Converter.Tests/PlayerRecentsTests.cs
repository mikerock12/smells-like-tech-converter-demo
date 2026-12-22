using SmellsLikeTech.Converter.Core.Player;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

public sealed class PlayerRecentsTests : IDisposable
{
    private readonly string folder = Path.Combine(Path.GetTempPath(), $"slt-player-recentes-{Guid.NewGuid():N}");

    public void Dispose()
    {
        if (Directory.Exists(folder)) Directory.Delete(folder, true);
    }

    [Fact]
    public void Recents_keep_the_latest_first_without_repeating_and_can_be_cleared()
    {
        var recents = new PlayerRecents(folder);
        Assert.Empty(recents.List());
        var now = DateTimeOffset.FromUnixTimeMilliseconds(1_800_000_000_000);
        recents.Add(@"C:\Mídias\show.mp4", now);
        recents.Add(@"C:\Mídias\faixa.flac", now.AddSeconds(1));
        var list = recents.Add(@"C:\MÍDIAS\SHOW.MP4", now.AddSeconds(2));
        Assert.Equal(2, list.Count);
        Assert.Equal(@"C:\MÍDIAS\SHOW.MP4", list[0].Path);
        Assert.Equal("video", list[0].Kind);
        Assert.Equal("audio", list[1].Kind);
        Assert.Equal(list, new PlayerRecents(folder).List());

        Assert.Single(recents.Remove(@"c:\mídias\faixa.flac"));
        recents.Add("relativo.mp3", now);
        Assert.Single(recents.List());
        recents.Clear();
        Assert.Empty(new PlayerRecents(folder).List());
    }

    [Fact]
    public void Recents_stop_at_the_limit_and_ignore_a_broken_file()
    {
        var recents = new PlayerRecents(folder);
        var now = DateTimeOffset.UtcNow;
        for (var i = 0; i < PlayerRecents.Limit + 5; i++) recents.Add($@"D:\a\{i}.png", now.AddSeconds(i));
        var list = recents.List();
        Assert.Equal(PlayerRecents.Limit, list.Count);
        Assert.Equal($@"D:\a\{PlayerRecents.Limit + 4}.png", list[0].Path);
        Assert.All(list, r => Assert.Equal("image", r.Kind));
        File.WriteAllText(Path.Combine(folder, "recentes.json"), "{quebrado");
        Assert.Empty(recents.List());
    }

    [Theory]
    [InlineData("a.mp3", "audio")]
    [InlineData("a.MKV", "video")]
    [InlineData("a.jxl", "image")]
    [InlineData("a.json", "text")]
    [InlineData("a.docx", "document")]
    [InlineData("a.pdf", "document")]
    public void Kind_follows_the_extension(string name, string kind) => Assert.Equal(kind, PlayerFileKinds.KindOf(name));
}
