using SmellsLikeTech.Converter.Core.Player;
using SmellsLikeTech.Converter.Engine.Music;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

/// <summary>Tradução local de legendas (P08.5): mesmo núcleo e mesmo catálogo da web e do Android.</summary>
public sealed class PlayerTranslationTests
{
    private static string Fixture(string name)
    {
        for (var dir = new DirectoryInfo(AppContext.BaseDirectory); dir is not null; dir = dir.Parent)
        {
            var path = Path.Combine(dir.FullName, "fixtures", "player", "traducao", name);
            if (File.Exists(path)) return path;
        }
        throw new FileNotFoundException($"fixtures/player/traducao/{name}");
    }

    [Fact]
    public void Catalog_Has_Both_Models_And_Pivot_Order()
    {
        Assert.Equal("en-pt", Assert.Single(PlayerTranslation.Steps(english: true)).Key);
        Assert.Equal(["mul-en", "en-pt"], PlayerTranslation.Steps(english: false).Select(model => model.Key));
        Assert.StartsWith("https://converter.smellsliketech.com.br/modelos/", PlayerTranslation.Address);
        foreach (var file in PlayerTranslation.Models.Values.SelectMany(model => model.Files))
        {
            Assert.StartsWith("opus-mt-", file.Name);
            Assert.Matches("^[0-9a-f]{64}$", file.Sha256);
        }
        Assert.True(PlayerTranslation.DownloadBytes(false) > PlayerTranslation.DownloadBytes(true));
    }

    [Fact]
    public void Splits_And_Rebuilds_Cues_With_The_Same_Times()
    {
        var tokenizer = File.ReadAllBytes(Fixture("en-pt.min.bin"));
        string[] cues = ["- Who's there?\n- It's me.", "♪♪", "<i>Hello, world!</i>", "Can you hear me? Hello?"];
        var calls = new List<(int Done, int Total)>();
        // Devolver a própria entrada (sem o prefixo de idioma e o fim) remonta o texto de origem.
        var rebuilt = PlayerTranslation.Run(tokenizer, cues, (sentences, report) =>
        {
            Assert.Equal(6, sentences.Count);
            Assert.Empty(sentences[2]);
            return sentences.Select((ids, index) => { report(index + 1); return ids; }).ToList();
        }, calls.Add);
        Assert.Equal(cues, rebuilt);
        Assert.Equal((6, 6), calls[^1]);
        Assert.Equal(2, PlayerTranslation.Pick([1f, 9f, 3f], padding: 1));
        Assert.Equal(256, PlayerTranslation.Limit(400));
    }

    [Fact]
    public void Missing_Sentence_Is_An_Error()
    {
        var tokenizer = File.ReadAllBytes(Fixture("en-pt.min.bin"));
        Assert.Throws<SmellsLikeTech.Converter.Core.ConversionException>(() =>
            PlayerTranslation.Run(tokenizer, ["Hello. World."], (sentences, _) => [sentences[0]]));
    }

    /// <summary>Com os modelos publicados numa pasta (SLT_PLAYER_TRADUCAO_MODELOS), traduz de verdade.</summary>
    [Fact]
    public void Real_Models_Translate_English_And_Spanish()
    {
        var folder = Environment.GetEnvironmentVariable("SLT_PLAYER_TRADUCAO_MODELOS");
        if (string.IsNullOrEmpty(folder)) return;
        using var http = new HttpClient();
        var translation = new PlayerTranslation(folder, http, (model, path) => new PlayerTranslationOnnx(model, path));
        Assert.True(translation.IsInstalled(english: false));
        var progress = new List<PlayerTranslation.Progress>();
        var english = translation.Translate([new SubtitleCue(6_500_000, 9_000_000, "- Who's there?\n- It's me, open the door.")], true,
            new SyncProgress<PlayerTranslation.Progress>(progress.Add), CancellationToken.None);
        var cue = Assert.Single(english);
        Assert.Equal((6_500_000L, 9_000_000L), (cue.Start, cue.End));
        Assert.Equal("- Quem está aí?\n- Sou eu, abra a porta.", cue.Text);
        var spanish = translation.Translate([new SubtitleCue(1_000_000, 3_000_000, "¿Dónde está la estación de tren?")], false, null, CancellationToken.None);
        Assert.Contains("estação", Assert.Single(spanish).Text);
        Assert.Contains(progress, item => item.Done == item.Total);
    }

    private sealed class SyncProgress<T>(Action<T> report) : IProgress<T>
    {
        public void Report(T value) => report(value);
    }
}
