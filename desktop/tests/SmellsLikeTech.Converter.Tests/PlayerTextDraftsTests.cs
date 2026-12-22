using SmellsLikeTech.Converter.Core.Player;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

public sealed class PlayerTextDraftsTests : IDisposable
{
    private readonly string folder = Path.Combine(Path.GetTempPath(), $"slt-player-drafts-{Guid.NewGuid():N}");

    public void Dispose()
    {
        if (Directory.Exists(folder)) Directory.Delete(folder, true);
    }

    [Fact]
    public void Drafts_are_per_file_expire_and_never_replace_the_opened_text()
    {
        var modified = DateTimeOffset.FromUnixTimeMilliseconds(1_700_000_000_000);
        var key = PlayerTextDrafts.Key("notas.txt", 12, modified);
        Assert.Matches("^[0-9a-f]{64}$", key);
        Assert.Equal(key, PlayerTextDrafts.Key("notas.txt", 12, modified));
        Assert.NotEqual(key, PlayerTextDrafts.Key("notas.txt", 12, modified, 1));
        Assert.NotEqual(key, PlayerTextDrafts.Key("notas.txt", 12, modified.AddMilliseconds(1)));

        var drafts = new PlayerTextDrafts(folder);
        var now = DateTimeOffset.FromUnixTimeMilliseconds(2_000_000_000_000);
        drafts.Save(new PlayerTextDraft(key, "notas.txt", "editado", now));
        Assert.Equal("editado", drafts.Recover(key, "original", now)?.Text);
        Assert.Null(drafts.Recover(key, "editado", now));
        Assert.Null(drafts.Recover(key, "original", now));

        drafts.Save(new PlayerTextDraft(key, "notas.txt", "antigo", now - PlayerTextDrafts.MaxAge - TimeSpan.FromSeconds(1)));
        Assert.Null(drafts.Recover(key, "original", now));

        var keys = Enumerable.Range(0, PlayerTextDrafts.Limit + 5).Select(index => PlayerTextDrafts.Key($"{index}.txt", index, modified)).ToList();
        for (var index = 0; index < keys.Count; ++index)
            drafts.Save(new PlayerTextDraft(keys[index], $"{index}.txt", index.ToString(), now.AddSeconds(index)));
        Assert.Equal(PlayerTextDrafts.Limit, Directory.GetFiles(folder, "*.json").Length);
        Assert.Empty(Directory.GetFiles(folder, "*.tmp"));
        Assert.Null(drafts.Recover(keys[0], "", now));
        Assert.NotNull(drafts.Recover(keys[^1], "", now));
    }

    [Fact]
    public void Damaged_or_foreign_draft_files_are_ignored()
    {
        var drafts = new PlayerTextDrafts(folder);
        var key = PlayerTextDrafts.Key("a.txt", 1, DateTimeOffset.UnixEpoch);
        Directory.CreateDirectory(folder);
        File.WriteAllText(Path.Combine(folder, key + ".json"), "{ incompleto");
        Assert.Null(drafts.Recover(key, "", DateTimeOffset.UtcNow));
        Assert.Throws<ArgumentException>(() => drafts.Delete("..\\fora"));
    }
}
